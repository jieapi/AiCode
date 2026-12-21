package com.aicode.feature.agent.presentation.external

import android.content.Context
import android.content.res.Configuration
import com.aicode.core.util.FileLogger
import com.aicode.core.workspace.model.WorkspaceRef
import com.aicode.feature.agent.domain.preferences.AppLanguageSettings
import com.aicode.feature.agent.domain.model.AgentImage
import com.aicode.feature.agent.domain.workflow.AgentEvent
import com.aicode.feature.agent.domain.workflow.AgentWorkflowRegistry
import com.aicode.feature.agent.domain.workflow.SessionRef
import com.aicode.feature.agent.domain.model.AgentAttachment
import com.aicode.feature.agent.domain.model.AgentUIMessage
import com.aicode.feature.agent.presentation.ChatMessagesState
import com.aicode.feature.agent.presentation.ExternalSessionUiMapper
import com.aicode.feature.agent.domain.model.MessageRole
import com.aicode.feature.agent.presentation.run.AgentRunManager
import com.aicode.feature.agent.domain.session.external.ExternalAttachmentContext
import com.aicode.feature.agent.domain.session.external.ExternalMessageBlock
import com.aicode.feature.agent.domain.session.external.ExternalSessionException
import com.aicode.feature.agent.domain.session.external.ExternalSessionMessage
import com.aicode.feature.agent.domain.session.external.ExternalSessionPage
import com.aicode.feature.agent.domain.session.external.ExternalSessionPort
import com.aicode.feature.agent.domain.session.external.ExternalSessionSummary
import com.aicode.feature.agent.domain.session.external.ExternalSessionWatch
import com.aicode.feature.agent.domain.session.external.ExternalSessionWatchApply
import com.aicode.feature.agent.domain.session.external.ExternalSessionWatchState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.UUID

data class ExternalRewindResult(val content: String, val attachments: List<AgentAttachment>)

class ExternalSessionController(
    private val context: Context,
    private val externalSessionPort: ExternalSessionPort,
    private val externalSessionWatch: ExternalSessionWatch,
    private val agentRunManager: AgentRunManager,
    private val workflowRegistry: AgentWorkflowRegistry,
    private val languageSettings: AppLanguageSettings,
    private val currentWorkspace: StateFlow<String>,
    private val currentLocalSessionId: StateFlow<String?>,
    private val scope: CoroutineScope,
    private val onSessionSelected: (String?) -> Unit
) {

    private val _activeExternalSession = MutableStateFlow<ExternalSessionSummary?>(null)
    val activeSession: StateFlow<ExternalSessionSummary?> = _activeExternalSession.asStateFlow()

    private val _externalMessagesState = MutableStateFlow(
        ChatMessagesState(null, emptyList(), loaded = false)
    )
    val messagesState: StateFlow<ChatMessagesState> = _externalMessagesState.asStateFlow()
    @Volatile
    private var externalRawMessages: List<ExternalSessionMessage> = emptyList()

    /**
     * languageFlow 的最新语言 tag：快照/订阅发布路径据此投影占位文案，不依赖 Application 资源
     * 何时更新。tag 为 null 是合法值（跟随系统），用 [selectedLanguageReceived] 区分
     * 「尚未收到任何值」——只有那时才回退到同步读取的已保存语言。
     */
    @Volatile
    private var selectedLanguageTag: String? = null
    @Volatile
    private var selectedLanguageReceived = false
    private var externalNextCursor: kotlinx.serialization.json.JsonElement? = null
    private var externalLoadJob: Job? = null
    @Volatile
    private var externalWatchJob: Job? = null
    @Volatile
    private var externalWatchState: ExternalSessionWatchState? = null
    @Volatile
    private var externalSelectionGeneration = 0L
    private var localSessionIdBeforeExternal: String? = null

    init {
        // 外部会话源刷新可能移除摘要或改变 backend/workspace：尽早停掉被动订阅，不触碰本机轮次与历史。
        scope.launch {
            externalSessionPort.groups.collect { groups ->
                val active = _activeExternalSession.value ?: return@collect
                val current = groups.asSequence()
                    .flatMap { it.sessions.asSequence() }
                    .firstOrNull { it.id == active.id }
                if (!isExternalSessionBound(active, current)) {
                    externalWatchJob?.cancel()
                    externalWatchJob = null
                    externalWatchState?.invalidate()
                }
            }
        }

        // 语言切换后 VM 不重建（Activity recreate 不清 ViewModel）：空闲的外部会话重读一次
        // 快照并按新语言重新投影占位文案。本地轮次进行中则跳过：轮次结束的重取快照会按新语言投影。
        scope.launch {
            languageSettings.languageFlow.drop(1).distinctUntilChanged().collect { tag ->
                // 先记住新语言：随后到达的快照/订阅发布路径（currentLocaleContext）按它投影，
                // 不等 MainActivity 更新 Application 资源。
                // 先写 tag 再置标记（均为 volatile）：读到标记为 true 时一定能读到对应的 tag。
                selectedLanguageTag = tag
                selectedLanguageReceived = true
                val session = _activeExternalSession.value ?: return@collect
                if (agentRunManager.isSessionRunning(session.id)) return@collect
                // 用 collector 收到的 tag 构建，而非 getLanguageSync()：DataStore 已发出
                // 新值时同步 prefs 可能尚未写入，读它会取到旧语言。
                loadExternalMessagesPage(
                    session = session,
                    cursor = null,
                    appendOlder = false,
                    localeContext = localeContextFor(tag),
                    startWatchAfterSnapshot = false
                )
            }
        }

        // 本机外部轮次启动时立即取消空闲长流，不等下一块；结束后由 onFinished 重取快照并重接。
        scope.launch {
            agentRunManager.agentStates.collect {
                val active = _activeExternalSession.value ?: return@collect
                if (!agentRunManager.isSessionRunning(active.id)) return@collect
                if (externalWatchJob?.isActive == true) {
                    externalWatchJob?.cancel()
                    externalWatchJob = null
                    externalWatchState?.invalidate()
                }
            }
        }
    }

    fun refreshSessions() {
        scope.launch(Dispatchers.IO) {
            runCatching {
                externalSessionPort.syncDeclaredSources()
                externalSessionPort.requestRefresh()
            }.onFailure {
                FileLogger.w(TAG, "刷新外部会话列表失败", it)
            }
        }
    }

    /** 工作区组头「新建」与聊天页「新建」先问插件；返回 null 表示不接管，由调用方走本地新建。 */
    suspend fun createSessionInWorkspace(workspaceRef: WorkspaceRef): ExternalSessionSummary? =
        externalSessionPort.createSessionInWorkspace(workspaceRef.backendInstanceId, workspaceRef.workspaceId)

    fun open(session: ExternalSessionSummary) {
        val previous = _activeExternalSession.value
        if (previous == null) {
            localSessionIdBeforeExternal = currentLocalSessionId.value
        } else if (previous.id != session.id) {
            val oldDir = externalAttachmentCacheDir(previous, externalSelectionGeneration)
            scope.launch(Dispatchers.IO) { oldDir.deleteRecursively() }
        }
        externalSelectionGeneration += 1
        val generation = externalSelectionGeneration
        externalLoadJob?.cancel()
        externalWatchJob?.cancel()
        externalWatchJob = null
        externalWatchState?.invalidate()
        val watchState = ExternalSessionWatchState(session.sourceKey, session.sessionId)
        externalWatchState = watchState
        val updateEpoch = watchState.beginEpoch()
        externalNextCursor = null
        externalRawMessages = emptyList()
        _activeExternalSession.value = session
        onSessionSelected(session.id)
        _externalMessagesState.value = ChatMessagesState(
            sessionId = session.id,
            messages = emptyList(),
            loaded = false,
            hasMore = false,
            isLoadingMore = true,
            limit = 0
        )
        externalLoadJob = scope.launch(Dispatchers.IO) {
            val page = loadExternalMessagesPage(
                session = session,
                cursor = null,
                appendOlder = false,
                selectionGeneration = generation,
                updateEpoch = updateEpoch,
                preserveExisting = false,
                startWatchAfterSnapshot = false
            )
            if (page != null) {
                startExternalWatch(
                    session = session,
                    selectionGeneration = generation,
                    updateEpoch = updateEpoch,
                    snapshotJustLoaded = true
                )
            }
        }
    }

    fun delete(session: ExternalSessionSummary, onDeleted: (Boolean) -> Unit = {}) {
        scope.launch(Dispatchers.IO) {
            val deleted = runCatching {
                agentRunManager.stopAgentSession(session.id)
                externalSessionPort.deleteSession(session.sourceKey, session.sessionId)
            }.onFailure {
                FileLogger.w(TAG, "删除外部会话失败: ${session.id}", it)
            }.getOrDefault(false)
            if (_activeExternalSession.value?.id == session.id) {
                close()
            }
            onDeleted(deleted)
        }
    }

    /** 编辑当前外部会话消息的文本块；命中消息时同步更新宿主视图，返回是否命中。 */
    fun editMessage(messageId: String, newContent: String): Boolean {
        val session = _activeExternalSession.value ?: return false
        val index = externalRawMessages.indexOfFirst { it.id == messageId }
        if (index < 0) return false
        val target = externalRawMessages[index]
        val nextBlocks = ArrayList<ExternalMessageBlock>(target.blocks.size + 1)
        var textPlaced = false
        for (block in target.blocks) {
            if (block is ExternalMessageBlock.Text) {
                if (!textPlaced) {
                    if (newContent.isNotEmpty()) nextBlocks.add(ExternalMessageBlock.Text(newContent))
                    textPlaced = true
                }
            } else {
                nextBlocks.add(block)
            }
        }
        if (!textPlaced && newContent.isNotEmpty()) nextBlocks.add(ExternalMessageBlock.Text(newContent))
        val next = externalRawMessages.toMutableList()
        next[index] = target.copy(blocks = nextBlocks)
        applyLocalExternalMessages(session, next)
        return true
    }

    /** 删除当前外部会话的一条消息；删除用户消息时连同后续消息一起移除，返回被移除的消息 id。 */
    fun deleteMessage(messageId: String): List<String>? {
        val session = _activeExternalSession.value ?: return null
        val index = externalRawMessages.indexOfFirst { it.id == messageId }
        if (index < 0) return null
        val target = externalRawMessages[index]
        val isUser = target.role.equals("user", ignoreCase = true)
        val deletedIds = if (isUser) {
            externalRawMessages.subList(index, externalRawMessages.size).map { it.id }
        } else {
            listOf(target.id)
        }
        val next = if (isUser) {
            externalRawMessages.take(index)
        } else {
            externalRawMessages.filterIndexed { i, _ -> i != index }
        }
        applyLocalExternalMessages(session, next)
        return deletedIds
    }

    /**
     * 回滚当前外部会话到指定消息之前：移除目标消息及其后的消息，返回目标消息的文本与附件供输入框回填。
     */
    fun rewindMessage(messageId: String): ExternalRewindResult? {
        val session = _activeExternalSession.value ?: return null
        val index = externalRawMessages.indexOfFirst { it.id == messageId }
        if (index < 0) return null
        val target = externalRawMessages[index]
        val uiMessage = ExternalSessionUiMapper.toUiMessages(
            listOf(target),
            externalAttachmentContext(session),
            ExternalSessionUiMapper.attachmentFallback(currentLocaleContext())
        ).firstOrNull { it.id == target.id } ?: return null
        applyLocalExternalMessages(session, externalRawMessages.take(index))
        return ExternalRewindResult(uiMessage.content, uiMessage.attachments)
    }

    private fun applyLocalExternalMessages(session: ExternalSessionSummary, messages: List<ExternalSessionMessage>) {
        val watchState = externalWatchState
        val applied = watchState?.applyLocalReplace(watchState.currentEpoch(), messages) == true
        externalRawMessages = if (applied) watchState!!.messages() else messages
        _externalMessagesState.value = _externalMessagesState.value.copy(
            sessionId = session.id,
            messages = ExternalSessionUiMapper.toUiMessages(
                externalRawMessages,
                externalAttachmentContext(session),
                ExternalSessionUiMapper.attachmentFallback(currentLocaleContext())
            ),
            loaded = true
        )
    }

    fun rename(session: ExternalSessionSummary, newTitle: String) {
        val trimmed = newTitle.trim()
        if (trimmed.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            runCatching {
                externalSessionPort.renameSession(session.sourceKey, session.sessionId, trimmed)
            }.onSuccess { updated ->
                if (updated != null && _activeExternalSession.value?.id == session.id) {
                    _activeExternalSession.value = updated
                }
            }.onFailure {
                FileLogger.w(TAG, "重命名外部会话失败: ${session.id}", it)
            }
        }
    }

    fun togglePin(session: ExternalSessionSummary) {
        scope.launch(Dispatchers.IO) {
            runCatching {
                externalSessionPort.pinSession(session.sourceKey, session.sessionId, !session.isPinned)
            }.onSuccess { updated ->
                if (updated != null && _activeExternalSession.value?.id == session.id) {
                    _activeExternalSession.value = updated
                }
            }.onFailure {
                FileLogger.w(TAG, "置顶外部会话失败: ${session.id}", it)
            }
        }
    }

    fun updateSummary(transform: (ExternalSessionSummary) -> ExternalSessionSummary) {
        val session = _activeExternalSession.value ?: return
        _activeExternalSession.value = transform(session)
        externalSessionPort.updateSummary(session.sourceKey, session.sessionId) { current ->
            transform(current)
        }
    }

    fun close() {
        if (_activeExternalSession.value == null) return
        clearExternalSessionState(restoreLocalSessionId = true)
    }

    fun leaveForLocalSwitch() {
        if (_activeExternalSession.value != null) {
            clearExternalSessionState(restoreLocalSessionId = false)
        }
    }

    private fun clearExternalSessionState(restoreLocalSessionId: Boolean) {
        externalLoadJob?.cancel()
        externalLoadJob = null
        externalWatchJob?.cancel()
        externalWatchJob = null
        externalWatchState?.invalidate()
        externalWatchState = null
        _activeExternalSession.value?.let { session ->
            val dir = externalAttachmentCacheDir(session, externalSelectionGeneration)
            scope.launch(Dispatchers.IO) { dir.deleteRecursively() }
        }
        externalNextCursor = null
        externalRawMessages = emptyList()
        _activeExternalSession.value = null
        _externalMessagesState.value = ChatMessagesState(null, emptyList(), loaded = false)
        if (restoreLocalSessionId) {
            val restoreId = localSessionIdBeforeExternal
            localSessionIdBeforeExternal = null
            onSessionSelected(restoreId)
        } else {
            localSessionIdBeforeExternal = null
        }
    }

    fun resetForWorkspaceSwitch() {
        _activeExternalSession.value = null
        externalLoadJob?.cancel()
        externalWatchJob?.cancel()
        externalWatchJob = null
        externalWatchState?.invalidate()
        externalWatchState = null
    }

    fun loadMoreMessages() {
        val session = _activeExternalSession.value ?: return
        val state = _externalMessagesState.value
        val cursor = externalNextCursor ?: return
        if (state.sessionId != session.id || !state.loaded || !state.hasMore || state.isLoadingMore) return
        if (_activeExternalSession.value?.id != session.id) return
        val watchState = externalWatchState ?: return
        val generation = externalSelectionGeneration
        val updateEpoch = watchState.currentEpoch()
        _externalMessagesState.value = state.copy(isLoadingMore = true)
        externalLoadJob = scope.launch(Dispatchers.IO) {
            loadExternalMessagesPage(
                session = session,
                cursor = cursor,
                appendOlder = true,
                selectionGeneration = generation,
                updateEpoch = updateEpoch
            )
        }
    }

    /** 外部历史附件是否仍属于当前打开的会话与已加载消息；供点击时二次确认。 */
    fun isAttachmentCurrent(attachment: AgentAttachment): Boolean {
        if (!attachment.hasExternalSource) return false
        val active = _activeExternalSession.value ?: return false
        if (active.id != attachment.externalSessionId || active.sourceKey != attachment.externalSourceKey) {
            return false
        }
        if (attachment.externalPluginId != active.pluginId) return false
        if (attachment.externalSelectionToken != externalSelectionToken(active)) return false
        val registered = externalSessionPort.findSession(active.id) ?: return false
        if (registered.pluginId != attachment.externalPluginId) return false
        return loadedAttachmentBlock(attachment) != null
    }

    /**
     * 用户点击外部历史附件后按块回读并落到私有缓存；失败返回 null，由 UI 提示，不写入聊天历史。
     *
     * 每次读取前后都校验会话身份与当前已加载消息块，避免会话 A/B 切换或来源移除后复用旧缓存。
     */
    suspend fun loadAttachment(attachment: AgentAttachment): File? {
        if (!attachment.hasExternalSource || !isAttachmentCurrent(attachment)) return null
        val sourceKey = attachment.externalSourceKey ?: return null
        val pluginId = attachment.externalPluginId ?: return null
        val sessionId = attachment.externalSessionId ?: return null
        val messageId = attachment.externalMessageId ?: return null
        val attachmentId = attachment.externalAttachmentId ?: return null
        val source = externalSessionPort.findSource(sourceKey) ?: return null
        if (source.pluginId != pluginId || !source.readAttachmentSupported) return null
        val block = loadedAttachmentBlock(attachment) ?: return null
        val declaredSize = (block.size ?: 0L).takeIf { it > 0L }
            ?: attachment.sizeBytes.takeIf { it > 0L }
        if ((declaredSize ?: 0L) > MAX_EXTERNAL_ATTACHMENT_BYTES) return null
        val selectionToken = externalSelectionToken(_activeExternalSession.value ?: return null)
        if (attachment.externalSelectionToken != selectionToken) return null
        val dir = externalAttachmentCacheDir(
            sourceKey = sourceKey,
            sessionId = sessionId,
            selectionToken = selectionToken
        )
        if (!dir.isDirectory && !dir.mkdirs()) return null
        val file = File(dir, "attachment-${UUID.randomUUID()}")
        return try {
            file.outputStream().use { output ->
                var offset = 0L
                var totalSize = declaredSize ?: 0L
                while (true) {
                    val chunk = externalSessionPort.readAttachment(
                        sourceKey = sourceKey,
                        sessionId = sessionId,
                        messageId = messageId,
                        attachmentId = attachmentId,
                        offset = offset,
                        maxBytes = EXTERNAL_ATTACHMENT_CHUNK_BYTES
                    )
                    if (!isAttachmentCurrent(attachment)) {
                        throw IllegalStateException("external session changed")
                    }
                    if (chunk.offset != offset) throw IllegalStateException("attachment offset mismatch")
                    if (chunk.size > MAX_EXTERNAL_ATTACHMENT_BYTES) {
                        throw IllegalStateException("attachment too large")
                    }
                    if (totalSize == 0L) totalSize = chunk.size
                    if (chunk.size > 0L && totalSize != chunk.size) throw IllegalStateException("attachment size changed")
                    if (chunk.data.isEmpty() && !chunk.eof) throw IllegalStateException("empty attachment chunk")
                    output.write(chunk.data)
                    offset += chunk.data.size
                    if (offset > MAX_EXTERNAL_ATTACHMENT_BYTES) throw IllegalStateException("attachment too large")
                    if (chunk.eof) {
                        if (offset == 0L) throw IllegalStateException("empty attachment")
                        if (totalSize > 0L && offset != totalSize) {
                            throw IllegalStateException("attachment ended early")
                        }
                        break
                    }
                }
            }
            if (!isAttachmentCurrent(attachment)) {
                file.delete()
                return null
            }
            val latestSource = externalSessionPort.findSource(sourceKey)
            if (latestSource?.pluginId != pluginId || !latestSource.readAttachmentSupported) {
                file.delete()
                return null
            }
            file
        } catch (e: CancellationException) {
            file.delete()
            throw e
        } catch (e: Exception) {
            file.delete()
            FileLogger.w(TAG, "读取外部会话附件失败: ${attachment.fileName}", e)
            null
        }
    }

    private fun loadedAttachmentBlock(attachment: AgentAttachment): ExternalMessageBlock.Attachment? {
        val message = externalRawMessages.firstOrNull { it.id == attachment.externalMessageId } ?: return null
        return message.blocks.filterIsInstance<ExternalMessageBlock.Attachment>()
            .firstOrNull { it.id == attachment.externalAttachmentId }
    }

    private fun externalAttachmentCacheDir(
        session: ExternalSessionSummary,
        generation: Long
    ): File = externalAttachmentCacheDir(session.sourceKey, session.id, generation.toString())

    private fun externalAttachmentCacheDir(
        sourceKey: String,
        sessionId: String,
        selectionToken: String
    ): File {
        val key = UUID.nameUUIDFromBytes(
            "$sourceKey\u0000$sessionId\u0000$selectionToken".toByteArray()
        )
        return File(context.cacheDir, "external-session-attachments/$key")
    }

    private fun externalSelectionToken(session: ExternalSessionSummary): String =
        "${session.sourceKey}#${session.pluginId}@${session.pluginVersion}#${session.id}#$externalSelectionGeneration"

    private fun isExternalSelectionCurrent(
        session: ExternalSessionSummary,
        selectionGeneration: Long
    ): Boolean =
        externalSelectionGeneration == selectionGeneration &&
            _activeExternalSession.value?.id == session.id

    /** 来源仍活跃不代表会话仍属于原 provider/工作区；摘要被移除或改挂时丢弃旧正文。 */
    private fun isExternalSessionBound(
        request: ExternalSessionSummary,
        current: ExternalSessionSummary?
    ): Boolean {
        if (current == null) return false
        if (current.id != request.id ||
            current.sourceKey != request.sourceKey ||
            current.sessionId != request.sessionId ||
            current.pluginId != request.pluginId
        ) {
            return false
        }
        if (request.backendId != null && current.backendId != request.backendId) return false
        if (request.workspaceId != null && current.workspaceId != request.workspaceId) return false
        return true
    }

    private fun isExternalSessionStillBound(request: ExternalSessionSummary): Boolean =
        isExternalSessionBound(request, externalSessionPort.findSession(request.id))

    /** 快照/分页回包同时受选中代际与会话绑定约束，旧代际不能把正文写进新选中会话。 */
    private fun isExternalPageRequestCurrent(
        session: ExternalSessionSummary,
        selectionGeneration: Long
    ): Boolean =
        isExternalSelectionCurrent(session, selectionGeneration) &&
            isExternalSessionStillBound(session)

    /** 回包可省略 backend/workspace 等元数据，合并时保留已登记值，避免后续路由丢失。 */
    private fun mergeExternalSessionSummary(
        request: ExternalSessionSummary,
        response: ExternalSessionSummary
    ): ExternalSessionSummary = response.copy(
        backendId = response.backendId ?: request.backendId,
        workspaceId = response.workspaceId ?: request.workspaceId,
        workflowId = response.workflowId ?: request.workflowId,
        providerId = response.providerId ?: request.providerId,
        model = response.model ?: request.model,
        reasoningEffort = response.reasoningEffort ?: request.reasoningEffort,
        pluginVersion = response.pluginVersion.ifBlank { request.pluginVersion }
    )

    private fun isExternalWatchCurrent(
        session: ExternalSessionSummary,
        watchState: ExternalSessionWatchState,
        selectionGeneration: Long,
        updateEpoch: Long
    ): Boolean =
        isExternalSelectionCurrent(session, selectionGeneration) &&
            isExternalSessionStillBound(session) &&
            externalWatchState === watchState &&
            watchState.isCurrent(updateEpoch)

    private fun externalAttachmentContext(session: ExternalSessionSummary): ExternalAttachmentContext =
        ExternalAttachmentContext(
            sourceKey = session.sourceKey,
            pluginId = session.pluginId,
            sessionId = session.id,
            selectionToken = externalSelectionToken(session),
            readSupported = externalSessionPort.supportsAttachmentRead(session.sourceKey)
        )

    private class ExternalWatchBudgetExceededException : Exception()

    /** 只接受与请求 id/source 完全一致的 readMessages 会话摘要，不能让普通回包重定向当前选中会话。 */
    private fun externalSessionSummaryMatches(
        request: ExternalSessionSummary,
        response: ExternalSessionSummary
    ): Boolean =
        response.id == request.id &&
            response.sessionId == request.sessionId &&
            response.sourceKey == request.sourceKey &&
            response.pluginId == request.pluginId

    /**
     * 拉取快照或更早一页。网络在 IO，状态应用与 UI 投影切回主线程，避免与 open/close/分页交叉写回。
     * 快照与分页共用 WatchState 的 epoch，迟到的旧结果直接丢弃；重取快照时保留用户已翻得的
     * 更早页面与深分页 cursor，且不覆盖快照读取期间被动流已更新的正文。
     */
    /**
     * 按语言 tag 构建的配置上下文：语言切换后 Application 资源更新与 Activity recreate
     * 之间存在窗口期，直接用 application context 投影会取到旧语言的占位文案。
     * tag 为空（跟随系统）时按当前系统 locale 构建。
     */
     private fun localeContextFor(tag: String?): Context {
        val locale = if (tag.isNullOrBlank()) {
            java.util.Locale.getDefault()
        } else {
            java.util.Locale.forLanguageTag(tag)
        }
        val config = Configuration(context.resources.configuration)
        config.setLocale(locale)
        return context.createConfigurationContext(config)
    }

    /** 快照/订阅发布路径用：按 languageFlow 的最新值投影附件占位文案（收到首帧前回退到已保存的语言）。 */
    private fun currentLocaleContext(): Context = localeContextFor(
        if (selectedLanguageReceived) selectedLanguageTag else languageSettings.getLanguageSync()
    )

    private suspend fun loadExternalMessagesPage(
        session: ExternalSessionSummary,
        cursor: kotlinx.serialization.json.JsonElement?,
        appendOlder: Boolean,
        selectionGeneration: Long = externalSelectionGeneration,
        updateEpoch: Long = externalWatchState?.currentEpoch() ?: 0L,
        preserveExisting: Boolean = !appendOlder && cursor == null,
        startWatchAfterSnapshot: Boolean = !appendOlder && cursor == null,
        localeContext: Context? = null
    ): ExternalSessionPage? {
        try {
            val page = externalSessionPort.readMessages(
                sourceKey = session.sourceKey,
                sessionId = session.sessionId,
                cursor = cursor,
                maxMessages = 50
            )
            return withContext(Dispatchers.Main.immediate) {
                val watchState = externalWatchState ?: return@withContext null
                if (!isExternalPageRequestCurrent(session, selectionGeneration)) return@withContext null
                val applied = if (appendOlder) {
                    watchState.applyOlderPage(updateEpoch, page.messages)
                } else {
                    watchState.applySnapshot(
                        epoch = updateEpoch,
                        messages = page.messages,
                        watchCursor = page.watchCursor,
                        preserveExisting = preserveExisting
                    )
                }
                if (!applied) {
                    if (_externalMessagesState.value.sessionId == session.id) {
                        _externalMessagesState.value = _externalMessagesState.value.copy(isLoadingMore = false)
                    }
                    return@withContext null
                }
                page.session?.let { refreshed ->
                    if (externalSessionSummaryMatches(session, refreshed)) {
                        _activeExternalSession.value = mergeExternalSessionSummary(session, refreshed)
                    }
                }
                externalRawMessages = watchState.messages()
                val nextCursor = when {
                    appendOlder -> page.nextCursor
                    !preserveExisting -> page.nextCursor
                    else -> externalNextCursor ?: page.nextCursor
                }
                externalNextCursor = nextCursor
                val hasMore = when {
                    appendOlder || !preserveExisting -> page.hasMore && page.nextCursor != null
                    else -> nextCursor != null || (page.hasMore && page.nextCursor != null)
                }
                val uiMessages = ExternalSessionUiMapper.toUiMessages(
                    externalRawMessages,
                    externalAttachmentContext(session),
                    ExternalSessionUiMapper.attachmentFallback(localeContext ?: currentLocaleContext())
                )
                _externalMessagesState.value = _externalMessagesState.value.copy(
                    sessionId = session.id,
                    messages = uiMessages,
                    loaded = true,
                    hasMore = hasMore,
                    isLoadingMore = false,
                    limit = _externalMessagesState.value.limit + 1
                )
                if (startWatchAfterSnapshot) {
                    startExternalWatch(
                        session = session,
                        selectionGeneration = selectionGeneration,
                        updateEpoch = updateEpoch,
                        snapshotJustLoaded = true
                    )
                }
                page
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FileLogger.w(TAG, "读取外部会话消息失败: ${session.id}", e)
            withContext(Dispatchers.Main.immediate) {
                if (!isExternalPageRequestCurrent(session, selectionGeneration)) return@withContext
                _externalMessagesState.value = _externalMessagesState.value.copy(
                    sessionId = session.id,
                    loaded = true,
                    isLoadingMore = false
                )
            }
            return null
        }
    }

    /**
     * 被动订阅只在没有本机外部轮次时保持。打开会话先读快照，再用 watchCursor 接续；
     * 断流用最后 cursor 重连，无 cursor 先重取快照。所有事件在写入前校验选中代际与状态 epoch。
     */
    private fun startExternalWatch(
        session: ExternalSessionSummary,
        selectionGeneration: Long,
        updateEpoch: Long,
        snapshotJustLoaded: Boolean
    ) {
        val watchState = externalWatchState ?: return
        if (!isExternalWatchCurrent(session, watchState, selectionGeneration, updateEpoch)) return
        if (agentRunManager.isSessionRunning(session.id)) return
        val source = externalSessionPort.findSource(session.sourceKey) ?: return
        if (!source.watchMessagesSupported) return
        externalWatchJob?.cancel()
        externalWatchJob = scope.launch(Dispatchers.IO) {
            var failures = 0
            var needsSnapshot = !snapshotJustLoaded
            while (isActive) {
                if (!isExternalWatchCurrent(session, watchState, selectionGeneration, updateEpoch)) return@launch
                if (agentRunManager.isSessionRunning(session.id)) return@launch
                if (needsSnapshot) {
                    loadExternalMessagesPage(
                        session = session,
                        cursor = null,
                        appendOlder = false,
                        selectionGeneration = selectionGeneration,
                        updateEpoch = updateEpoch,
                        preserveExisting = true,
                        startWatchAfterSnapshot = false
                    ) ?: return@launch
                    needsSnapshot = false
                }
                var received = false
                try {
                    externalSessionWatch.watchMessages(
                        sourceKey = session.sourceKey,
                        sessionId = session.sessionId,
                        afterCursor = watchState.lastCursor()
                    ).collect { event ->
                        val result = withContext(Dispatchers.Main.immediate) {
                            if (!isExternalWatchCurrent(session, watchState, selectionGeneration, updateEpoch)) {
                                return@withContext ExternalSessionWatchApply.STALE
                            }
                            if (agentRunManager.isSessionRunning(session.id)) {
                                return@withContext ExternalSessionWatchApply.STALE
                            }
                            val applied = watchState.applyUpsert(updateEpoch, event)
                            if (applied == ExternalSessionWatchApply.ADDED ||
                                applied == ExternalSessionWatchApply.UPDATED
                            ) {
                                publishExternalMessages(session, watchState, selectionGeneration, updateEpoch)
                                runCatching {
                                    externalSessionWatch.registerWatchAttachments(
                                        sourceKey = session.sourceKey,
                                        sessionId = session.sessionId,
                                        messages = listOf(event.message)
                                    )
                                }.onFailure {
                                    FileLogger.w(TAG, "登记外部订阅附件失败: ${session.id}", it)
                                }
                            }
                            applied
                        }
                        when (result) {
                            ExternalSessionWatchApply.STALE ->
                                throw CancellationException("stale external watch epoch")
                            ExternalSessionWatchApply.OVER_BUDGET ->
                                throw ExternalWatchBudgetExceededException()
                            ExternalSessionWatchApply.ADDED,
                            ExternalSessionWatchApply.UPDATED -> received = true
                            ExternalSessionWatchApply.DUPLICATE,
                            ExternalSessionWatchApply.REPLAYED,
                            ExternalSessionWatchApply.INVALID -> Unit
                        }
                    }
                } catch (e: ExternalWatchBudgetExceededException) {
                    FileLogger.i(TAG, "外部会话订阅超出被动窗口，重取快照: ${session.id}")
                    needsSnapshot = true
                    failures = 0
                    delay(externalSessionWatch.backoffMs(1))
                    continue
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (externalSessionWatch.shouldFallBackToHistory(e)) {
                        FileLogger.i(TAG, "外部会话被动订阅不可用，保留历史分页: ${session.id}")
                        return@launch
                    }
                    FileLogger.w(TAG, "外部会话订阅断流，准备重连: ${session.id} [${watchErrorSummary(e)}]")
                }
                if (!isExternalWatchCurrent(session, watchState, selectionGeneration, updateEpoch)) return@launch
                if (agentRunManager.isSessionRunning(session.id)) return@launch
                if (received) failures = 0 else failures += 1
                if (failures >= externalSessionWatch.maxFailuresWithoutProgress) {
                    FileLogger.w(TAG, "外部会话订阅连续无进展，停止重试: ${session.id}")
                    return@launch
                }
                if (watchState.lastCursor() == null) needsSnapshot = true
                delay(externalSessionWatch.backoffMs(if (received) 1 else failures))
            }
        }
    }

    private fun publishExternalMessages(
        session: ExternalSessionSummary,
        watchState: ExternalSessionWatchState,
        selectionGeneration: Long,
        updateEpoch: Long
    ): Boolean {
        if (!isExternalWatchCurrent(session, watchState, selectionGeneration, updateEpoch)) return false
        externalRawMessages = watchState.messages()
        val uiMessages = ExternalSessionUiMapper.toUiMessages(
            externalRawMessages,
            externalAttachmentContext(session),
            ExternalSessionUiMapper.attachmentFallback(currentLocaleContext())
        )
        _externalMessagesState.value = _externalMessagesState.value.copy(
            sessionId = session.id,
            messages = uiMessages,
            loaded = true
        )
        return true
    }

    private fun watchErrorSummary(error: Throwable): String =
        (error as? ExternalSessionException)?.code
            ?: error.message?.take(120)
            ?: error.javaClass.simpleName

    /** 外部会话所选工作流是否接收附件；内建工作流支持图片，插件工作流按清单能力协商。 */
    fun supportsAttachments(session: ExternalSessionSummary): Boolean {
        val workflowId = session.workflowId
        if (workflowId.isNullOrBlank() || workflowId == AgentWorkflowRegistry.BUILTIN_WORKFLOW_ID) return true
        val descriptor = workflowRegistry.findDescriptor(workflowId) ?: return false
        return descriptor.pluginId == null || descriptor.capabilities.attachments
    }

    fun sendTurn(
        session: ExternalSessionSummary,
        displayRequest: String,
        modelRequest: String,
        projectRoot: String,
        inputImages: List<AgentImage> = emptyList(),
        inputAttachments: List<AgentAttachment> = emptyList()
    ) {
        if (agentRunManager.isSessionRunning(session.id)) return
        val selectionGeneration = externalSelectionGeneration
        // 本机轮次启动即停掉空闲订阅并作废在途快照/分页：语言切换触发的重读若在本轮发送后才回来，
        // 会整体替换 UI 消息，把刚发出的消息与流式回复从界面抹掉。订阅在这里同步取消，agentStates
        // 收集器随后不会再推进 epoch，轮次结束的重取快照因此可以绑定本轮的 turnEpoch：下一轮若先于
        // onFinished 启动，旧轮次迟到的快照会被新 epoch 拒绝。
        externalWatchJob?.cancel()
        externalWatchJob = null
        externalWatchState?.invalidate()
        val turnEpoch = externalWatchState?.currentEpoch() ?: 0L
        val now = System.currentTimeMillis()
        val userMsgId = "ext-user-$now-${UUID.randomUUID()}"
        val historySnapshot = ExternalSessionUiMapper.toAgentHistory(externalRawMessages)
        val pluginWorkflowAttachments = !session.workflowId.isNullOrBlank() &&
            session.workflowId != AgentWorkflowRegistry.BUILTIN_WORKFLOW_ID &&
            supportsAttachments(session)
        val hasAttachments = inputImages.isNotEmpty() || inputAttachments.isNotEmpty()
        val requestForTurn = if (pluginWorkflowAttachments && hasAttachments) displayRequest else modelRequest
        val userUiMessage = AgentUIMessage(
            id = userMsgId,
            role = MessageRole.USER,
            content = displayRequest,
            timestamp = now,
            attachments = inputAttachments
        )
        externalRawMessages = externalRawMessages + ExternalSessionMessage(
            id = userMsgId,
            role = "user",
            blocks = buildList {
                if (displayRequest.isNotBlank()) add(ExternalMessageBlock.Text(displayRequest))
                inputAttachments.forEach { attachment ->
                    add(
                        ExternalMessageBlock.Attachment(
                            name = attachment.fileName,
                            mimeType = attachment.mimeType,
                            size = attachment.sizeBytes,
                            isImage = attachment.isImage
                        )
                    )
                }
            },
            timestamp = now
        )
        if (_activeExternalSession.value?.id == session.id) {
            _externalMessagesState.value = _externalMessagesState.value.copy(
                sessionId = session.id,
                loaded = true,
                messages = _externalMessagesState.value.messages + userUiMessage
            )
        }
        // 带工作区 ID 时只按 ID 解析归属：传路径会触发与已注册工作区路径的一致性校验。
        val workspacePath = projectRoot.ifBlank {
            if (session.workspaceId.isNullOrBlank()) currentWorkspace.value else ""
        }
        val launchJob = agentRunManager.launchExternalTurn(
            externalSessionId = session.id,
            workflowId = session.workflowId,
            request = requestForTurn,
            workspacePath = workspacePath,
            history = historySnapshot,
            providerId = session.providerId,
            model = session.model,
            reasoningEffort = session.reasoningEffort,
            workspaceId = session.workspaceId,
            backendId = session.backendId,
            sessionRef = SessionRef.External(
                owner = session.pluginId,
                opaqueId = session.id,
                sourceKey = session.sourceKey
            ),
            inputImages = inputImages,
            inputAttachments = inputAttachments,
            onCommittedEvent = { event ->
                if (externalSelectionGeneration != selectionGeneration ||
                    _activeExternalSession.value?.id != session.id
                ) {
                    return@launchExternalTurn
                }
                val appended = when (event) {
                    is AgentEvent.AssistantText -> AgentUIMessage(
                        id = event.messageId,
                        role = MessageRole.ASSISTANT,
                        content = event.content,
                        timestamp = System.currentTimeMillis(),
                        reasoning = event.reasoning.takeIf { it.isNotBlank() },
                        attachments = event.attachments,
                        inputTokens = event.inputTokens,
                        outputTokens = event.outputTokens,
                        cachedInputTokens = event.cachedInputTokens,
                        ttfbMillis = event.ttfbMillis,
                        generationWindowMillis = event.generationWindowMillis
                    )
                    is AgentEvent.ToolCallFinished -> AgentUIMessage(
                        id = "tool_${event.id}",
                        role = MessageRole.TOOL,
                        content = event.result,
                        timestamp = System.currentTimeMillis(),
                        toolName = event.toolName,
                        toolArgs = event.argsPreview.orEmpty(),
                        isError = event.isError,
                        attachments = event.attachments
                    )
                    else -> null
                }
                if (appended != null) {
                    _externalMessagesState.value = _externalMessagesState.value.copy(
                        sessionId = session.id,
                        messages = _externalMessagesState.value.messages.filterNot { it.id == appended.id } + appended
                    )
                }
            },
            onFinished = {
                externalSessionPort.clearThinking(session.id)
                if (_activeExternalSession.value?.id == session.id) {
                    loadExternalMessagesPage(session, cursor = null, appendOlder = false, updateEpoch = turnEpoch)
                }
            }
        )
        if (launchJob.isCompleted) {
            // 启动被拒（rejectRun 返回已完成的 Job，onFinished 不会执行）：上面的 invalidate 已让
            // watch 订阅的 epoch 失效，下一块即因 STALE 退出且无人重接；按当前 epoch 续接订阅。
            startExternalWatch(
                session = session,
                selectionGeneration = selectionGeneration,
                updateEpoch = turnEpoch,
                snapshotJustLoaded = true
            )
        }
    }

    private companion object {
        const val TAG = "ExternalSessionController"
    }
}

private const val MAX_EXTERNAL_ATTACHMENT_BYTES = 32L * 1024 * 1024
private const val EXTERNAL_ATTACHMENT_CHUNK_BYTES = 256 * 1024
