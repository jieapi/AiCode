package com.aicode.feature.settings.presentation

import android.content.Context
import android.content.Intent
import com.aicode.R
import com.aicode.core.util.AILogger
import com.aicode.core.util.FileLogger
import com.aicode.feature.agent.domain.repository.ChatSessionRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class SettingsLogViewer(
    private val context: Context,
    private val chatSessionRepository: ChatSessionRepository,
    private val scope: CoroutineScope
) {
    private val _logViewerState = MutableStateFlow(LogViewerUiState())
    val state: StateFlow<LogViewerUiState> = _logViewerState.asStateFlow()
    private var logLoadJob: Job? = null
    @Volatile
    private var lastLoadedLogSignature: String? = null

    fun refreshLogs(filterServerName: String? = _logViewerState.value.filterServerName, silent: Boolean = false) {
        val normalizedServer = filterServerName?.takeIf { it.isNotBlank() }
        val current = _logViewerState.value
        val forceAppSource = normalizedServer != null && current.source != LogSourceTab.APP
        loadLogs(
            source = if (forceAppSource) LogSourceTab.APP else current.source,
            filterServerName = normalizedServer,
            filterTag = if (normalizedServer != null && normalizedServer != current.filterServerName) null else current.filterTag,
            levelFilter = if (normalizedServer != null && normalizedServer != current.filterServerName) LogLevelFilter.ALL else current.levelFilter,
            preferredFileName = if (forceAppSource) null else current.selectedFileName,
            maxVisibleLines = current.maxVisibleLines,
            maxVisibleAiBlocks = current.maxVisibleAiBlocks,
            silent = silent
        )
    }

    fun selectLogSource(source: LogSourceTab) {
        val current = _logViewerState.value
        if (current.source == source) return
        lastLoadedLogSignature = null
        loadLogs(
            source = source,
            filterServerName = if (source == LogSourceTab.APP) current.filterServerName else null,
            filterTag = if (source == LogSourceTab.APP) current.filterTag else null,
            levelFilter = if (source == LogSourceTab.APP) current.levelFilter else LogLevelFilter.ALL,
            preferredFileName = null,
            maxVisibleLines = LogViewerUiState.INITIAL_LOG_LINES,
            maxVisibleAiBlocks = LogViewerUiState.INITIAL_AI_BLOCKS,
            silent = false
        )
    }

    fun selectLogFile(fileName: String) {
        val current = _logViewerState.value
        lastLoadedLogSignature = null
        loadLogs(
            source = current.source,
            filterServerName = current.filterServerName,
            filterTag = current.filterTag,
            levelFilter = current.levelFilter,
            preferredFileName = fileName,
            maxVisibleLines = LogViewerUiState.INITIAL_LOG_LINES,
            maxVisibleAiBlocks = LogViewerUiState.INITIAL_AI_BLOCKS,
            silent = false
        )
    }

    fun setLogLevelFilter(levelFilter: LogLevelFilter) {
        val current = _logViewerState.value
        if (current.levelFilter == levelFilter) return
        lastLoadedLogSignature = null
        loadLogs(
            source = current.source,
            filterServerName = current.filterServerName,
            filterTag = current.filterTag,
            levelFilter = levelFilter,
            preferredFileName = current.selectedFileName,
            maxVisibleLines = LogViewerUiState.INITIAL_LOG_LINES,
            maxVisibleAiBlocks = current.maxVisibleAiBlocks,
            silent = false
        )
    }

    fun setLogTagFilter(tag: String?) {
        val normalized = tag?.takeIf { it.isNotBlank() }
        val current = _logViewerState.value
        if (current.filterTag == normalized) return
        lastLoadedLogSignature = null
        loadLogs(
            source = current.source,
            filterServerName = current.filterServerName,
            filterTag = normalized,
            levelFilter = current.levelFilter,
            preferredFileName = current.selectedFileName,
            maxVisibleLines = LogViewerUiState.INITIAL_LOG_LINES,
            maxVisibleAiBlocks = current.maxVisibleAiBlocks,
            silent = false
        )
    }

    fun loadEarlierLogs() {
        val current = _logViewerState.value
        if (!current.hasMoreEarlier || current.loading) return
        lastLoadedLogSignature = null
        loadLogs(
            source = current.source,
            filterServerName = current.filterServerName,
            filterTag = current.filterTag,
            levelFilter = current.levelFilter,
            preferredFileName = current.selectedFileName,
            maxVisibleLines = if (current.source == LogSourceTab.APP) {
                current.maxVisibleLines + LogViewerUiState.LOG_LINES_PAGE_STEP
            } else {
                current.maxVisibleLines
            },
            maxVisibleAiBlocks = if (current.source == LogSourceTab.AI) {
                current.maxVisibleAiBlocks + LogViewerUiState.AI_BLOCKS_PAGE_STEP
            } else {
                current.maxVisibleAiBlocks
            },
            silent = false
        )
    }

    /** 展开 AI 调用卡片时按需读取该条目的完整请求/响应正文。 */
    fun loadAiBlockDetail(seq: Int) {
        val current = _logViewerState.value
        if (current.source != LogSourceTab.AI || seq in current.aiBlockDetails) return
        val fileName = current.selectedFileName ?: return
        val block = current.aiBlocks.firstOrNull { it.seq == seq } ?: return

        scope.launch {
            val detail = withContext(Dispatchers.IO) {
                val file = AILogger.listLogFiles().firstOrNull { it.name == fileName }
                    ?: return@withContext null
                runCatching { LogViewerHelper.readAiBlockDetail(file, block, context.getString(R.string.log_ai_block_truncated_notice)) }.getOrNull()
            } ?: return@launch
            _logViewerState.update { state ->
                if (state.selectedFileName == fileName && state.source == LogSourceTab.AI) {
                    state.copy(aiBlockDetails = state.aiBlockDetails + (seq to detail))
                } else {
                    state
                }
            }
        }
    }

    fun deleteLogFile(fileName: String) {
        val current = _logViewerState.value
        lastLoadedLogSignature = null
        scope.launch {
            withContext(Dispatchers.IO) {
                when (current.source) {
                    LogSourceTab.APP -> FileLogger.deleteLogFile(fileName)
                    LogSourceTab.AI -> AILogger.deleteLogFile(fileName)
                    LogSourceTab.CRASH -> FileLogger.deleteCrashTraceFile(fileName)
                }
            }
            val nextPreferred = if (current.selectedFileName == fileName) null else current.selectedFileName
            loadLogs(
                source = current.source,
                filterServerName = current.filterServerName,
                filterTag = current.filterTag,
                levelFilter = current.levelFilter,
                preferredFileName = nextPreferred,
                maxVisibleLines = LogViewerUiState.INITIAL_LOG_LINES,
                maxVisibleAiBlocks = LogViewerUiState.INITIAL_AI_BLOCKS,
                silent = false
            )
        }
    }

    fun clearLogs(currentSourceOnly: Boolean) {
        val current = _logViewerState.value
        lastLoadedLogSignature = null
        scope.launch {
            withContext(Dispatchers.IO) {
                if (currentSourceOnly) {
                    when (current.source) {
                        LogSourceTab.APP -> FileLogger.clearLogs()
                        LogSourceTab.AI -> AILogger.clearLogs()
                        LogSourceTab.CRASH -> FileLogger.clearCrashTraces()
                    }
                } else {
                    FileLogger.clearLogs()
                    AILogger.clearLogs()
                    FileLogger.clearCrashTraces()
                }
            }
            loadLogs(
                source = current.source,
                filterServerName = current.filterServerName,
                filterTag = current.filterTag,
                levelFilter = current.levelFilter,
                preferredFileName = null,
                maxVisibleLines = LogViewerUiState.INITIAL_LOG_LINES,
                maxVisibleAiBlocks = LogViewerUiState.INITIAL_AI_BLOCKS,
                silent = false
            )
        }
    }

    fun prepareShareCurrentLog(
        onReady: (Intent) -> Unit,
        onError: (String) -> Unit
    ) {
        val current = _logViewerState.value
        val fileName = current.selectedFileName
        if (fileName == null) {
            onError(context.getString(R.string.settings_log_no_files))
            return
        }
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val file = when (current.source) {
                        LogSourceTab.APP -> FileLogger.listLogFiles().firstOrNull { it.name == fileName }
                        LogSourceTab.AI -> AILogger.listLogFiles().firstOrNull { it.name == fileName }
                        LogSourceTab.CRASH -> FileLogger.listCrashTraceFiles().firstOrNull { it.name == fileName }
                    } ?: error(context.getString(R.string.settings_log_no_files))
                    LogViewerHelper.buildShareSingleFileIntent(
                        context = context,
                        file = file,
                        isCrashPb = current.source == LogSourceTab.CRASH && file.name.endsWith(".pb", ignoreCase = true)
                    )
                }
            }
            result.onSuccess(onReady)
                .onFailure { onError(context.getString(R.string.log_share_failed, it.message ?: "")) }
        }
    }

    fun prepareShareAllLogs(
        onReady: (Intent) -> Unit,
        onError: (String) -> Unit
    ) {
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    LogViewerHelper.buildShareAllZipIntent(context)
                        ?: error(context.getString(R.string.settings_log_no_files))
                }
            }
            result.onSuccess(onReady)
                .onFailure { onError(context.getString(R.string.log_share_failed, it.message ?: "")) }
        }
    }

    private fun loadLogs(
        source: LogSourceTab,
        filterServerName: String?,
        filterTag: String?,
        levelFilter: LogLevelFilter,
        preferredFileName: String?,
        maxVisibleLines: Int,
        maxVisibleAiBlocks: Int,
        silent: Boolean
    ) {
        logLoadJob?.cancel()
        logLoadJob = scope.launch {
            if (!silent) {
                _logViewerState.update {
                    it.copy(
                        source = source,
                        loading = true,
                        filterServerName = filterServerName,
                        filterTag = filterTag,
                        levelFilter = levelFilter,
                        maxVisibleLines = maxVisibleLines,
                        maxVisibleAiBlocks = maxVisibleAiBlocks,
                        error = null
                    )
                }
            }
            val state = withContext(Dispatchers.IO) {
                runCatching {
                    when (source) {
                        LogSourceTab.APP -> loadAppLogsState(
                            filterServerName = filterServerName,
                            filterTag = filterTag,
                            levelFilter = levelFilter,
                            preferredFileName = preferredFileName,
                            maxVisibleLines = maxVisibleLines,
                            silent = silent
                        )
                        LogSourceTab.AI -> loadAiLogsState(
                            preferredFileName = preferredFileName,
                            maxVisibleAiBlocks = maxVisibleAiBlocks
                        )
                        LogSourceTab.CRASH -> loadCrashLogsState(
                            preferredFileName = preferredFileName
                        )
                    }
                }.getOrElse { e ->
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    LogViewerUiState(
                        source = source,
                        filterServerName = filterServerName,
                        filterTag = filterTag,
                        levelFilter = levelFilter,
                        maxVisibleLines = maxVisibleLines,
                        maxVisibleAiBlocks = maxVisibleAiBlocks,
                        error = context.getString(R.string.settings_log_read_failed, e.message ?: "")
                    )
                }
            }
            if (state != null) {
                _logViewerState.value = state
            }
        }
    }

    private fun loadAppLogsState(
        filterServerName: String?,
        filterTag: String?,
        levelFilter: LogLevelFilter,
        preferredFileName: String?,
        maxVisibleLines: Int,
        silent: Boolean
    ): LogViewerUiState? {
        val rawFiles = FileLogger.listLogFiles()
        val files = rawFiles.reversed().map { file ->
            LogFileItem(
                fileName = file.name,
                displayName = file.name.removePrefix("log-").removeSuffix(".txt"),
                sizeBytes = file.length(),
                lastModified = file.lastModified()
            )
        }
        val todayName = "log-${java.time.LocalDate.now()}.txt"
        val selected = rawFiles.firstOrNull { it.name == preferredFileName }
            ?: rawFiles.firstOrNull { it.name == todayName }
            ?: rawFiles.lastOrNull()
        if (selected == null) {
            lastLoadedLogSignature = null
            return LogViewerUiState(
                source = LogSourceTab.APP,
                files = files,
                filterServerName = filterServerName,
                filterTag = filterTag,
                levelFilter = levelFilter,
                maxVisibleLines = maxVisibleLines
            )
        }

        val signature = "APP|${selected.name}|${selected.length()}|${selected.lastModified()}|$filterServerName|$filterTag|$levelFilter|$maxVisibleLines"
        if (silent && signature == lastLoadedLogSignature) {
            return null
        }

        val tail = LogViewerHelper.readFilteredAppLogTail(
            file = selected,
            mcpServerName = filterServerName,
            levelFilter = levelFilter,
            tagFilter = filterTag,
            maxLines = maxVisibleLines
        )
        lastLoadedLogSignature = signature
        return LogViewerUiState(
            source = LogSourceTab.APP,
            files = files,
            selectedFileName = selected.name,
            filterServerName = filterServerName,
            filterTag = filterTag,
            levelFilter = levelFilter,
            maxVisibleLines = maxVisibleLines,
            content = tail.visibleLines.joinToString("\n"),
            totalLines = tail.totalLines,
            shownLines = tail.visibleLines.size,
            hasMoreEarlier = tail.hasMoreEarlier
        )
    }

    private suspend fun loadAiLogsState(
        preferredFileName: String?,
        maxVisibleAiBlocks: Int
    ): LogViewerUiState {
        val rawFiles = AILogger.listLogFiles().sortedByDescending { it.lastModified() }
        val sessionTitles = runCatching {
            chatSessionRepository.getAllOnce().associate { it.id to it.title }
        }.getOrDefault(emptyMap())

        val files = rawFiles.map { file ->
            val archiveSuffix = file.name.substringAfter(".log", "").takeIf { it.startsWith(".") }
            val sessionId = file.name
                .removePrefix("session-")
                .substringBefore(".log")
            val title = sessionTitles[sessionId]?.takeIf { it.isNotBlank() }
            val shortId = sessionId.take(8)
            val display = when {
                title != null && archiveSuffix != null -> "$title ($archiveSuffix)"
                title != null -> title
                archiveSuffix != null -> "${shortId}$archiveSuffix"
                else -> shortId
            }
            LogFileItem(
                fileName = file.name,
                displayName = display,
                sizeBytes = file.length(),
                lastModified = file.lastModified(),
                subLabel = "session-$shortId"
            )
        }
        val selected = rawFiles.firstOrNull { it.name == preferredFileName } ?: rawFiles.firstOrNull()
        if (selected == null) {
            return LogViewerUiState(source = LogSourceTab.AI, files = files)
        }

        val allBlocks = LogViewerHelper.indexAiLogFile(selected)
        val visibleBlocks = allBlocks.takeLast(maxVisibleAiBlocks)
        return LogViewerUiState(
            source = LogSourceTab.AI,
            files = files,
            selectedFileName = selected.name,
            maxVisibleAiBlocks = maxVisibleAiBlocks,
            aiBlocks = visibleBlocks,
            aiBlockDetails = emptyMap(),
            totalLines = allBlocks.size,
            shownLines = visibleBlocks.size,
            hasMoreEarlier = allBlocks.size > visibleBlocks.size
        )
    }

    private fun loadCrashLogsState(preferredFileName: String?): LogViewerUiState {
        val rawFiles = FileLogger.listCrashTraceFiles()
        val files = rawFiles.map { file ->
            val display = file.name
                .removePrefix("tombstone-")
                .removeSuffix(".pb")
                .removeSuffix(".txt")
            LogFileItem(
                fileName = file.name,
                displayName = display,
                sizeBytes = file.length(),
                lastModified = file.lastModified(),
                subLabel = if (file.name.endsWith(".pb", ignoreCase = true)) "Native Tombstone" else file.name
            )
        }
        val selected = rawFiles.firstOrNull { it.name == preferredFileName } ?: rawFiles.firstOrNull()
        if (selected == null) {
            return LogViewerUiState(source = LogSourceTab.CRASH, files = files)
        }

        val text = LogViewerHelper.readCrashTraceText(selected) { name, size ->
            context.getString(R.string.log_tombstone_unparsable, name, size)
        }
        val lines = text.lineSequence().count()
        return LogViewerUiState(
            source = LogSourceTab.CRASH,
            files = files,
            selectedFileName = selected.name,
            content = text,
            totalLines = lines,
            shownLines = lines
        )
    }
}
