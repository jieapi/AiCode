package com.aicode.feature.plugin.runtime

import com.aicode.core.util.FileLogger
import com.aicode.feature.plugin.domain.PluginHostException
import com.aicode.feature.plugin.domain.PluginManager
import com.aicode.feature.agent.domain.session.external.ExternalAttachmentChunk
import com.aicode.feature.agent.domain.session.external.ExternalMessageBlock
import com.aicode.feature.agent.domain.session.external.ExternalSessionMessage
import com.aicode.feature.agent.domain.session.external.ExternalSessionPage
import com.aicode.feature.plugin.domain.session.ExternalSessionSource
import com.aicode.feature.agent.domain.session.external.ExternalSessionSummary
import com.aicode.feature.agent.domain.session.external.ExternalSessionUsage
import com.aicode.feature.agent.domain.session.external.ExternalSessionWatchEvent
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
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

/**
 * 协调已激活插件声明的 `contributes.sessions` 外部会话源：
 * 同步已声明源、触发刷新、分页读取消息与会话管理（新建/重命名/置顶/删除），
 * 统一通过 `runtimeManager.invoke(..., method = "sessions.invoke")` 调用插件运行时。
 */
@Singleton
class ExternalSessionService @Inject constructor(
    private val pluginManager: PluginManager,
    private val runtimeManager: PluginRuntimeManager,
    private val store: ExternalSessionStore
) {

    private data class AttachmentIdentity(
        val pluginId: String,
        val sourceKey: String,
        val sessionId: String,
        val messageId: String,
        val attachmentId: String,
        val mimeType: String,
        val size: Long
    )

    private val attachmentLock = Any()
    private val attachmentIndex = object : LinkedHashMap<String, AttachmentIdentity>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, AttachmentIdentity>?): Boolean =
            size > MAX_TRACKED_ATTACHMENTS
    }

    /** 订阅块正文由宿主历史解析器统一解码；缺稳定 ID 时返回 null，不生成分页兜底 ID。 */
    private val watchMessageDecoder = ExternalSessionMessageDecoder { messageObj ->
        val id = messageObj["id"]?.stringVal()?.trim()?.takeIf { it.isNotEmpty() }
            ?: return@ExternalSessionMessageDecoder null
        parseMessage(messageObj, 0).copy(id = id)
    }

    fun syncDeclaredSources(): List<ExternalSessionSource> {
        pluginManager.ensureLoaded()
        val languageTag = Locale.getDefault().toLanguageTag()
        val sources = pluginManager.plugins.value
            .filter { it.isActive }
            .flatMap { plugin ->
                val pluginName = plugin.manifest?.name?.resolve(languageTag)
                    ?.takeIf { it.isNotBlank() } ?: plugin.id
                plugin.content.sessions.map { def ->
                    ExternalSessionSource(
                        key = def.key,
                        pluginId = def.pluginId,
                        pluginVersion = def.pluginVersion,
                        pluginName = pluginName,
                        title = def.title.resolve(languageTag).ifBlank { def.localId },
                        handlers = def.handlers,
                        runtime = def.runtime
                    )
                }
            }
        store.syncSources(sources)
        if (sources.isNotEmpty() || store.groups.value.isNotEmpty()) {
            val activeKeys = sources.mapTo(HashSet()) { it.key }
            synchronized(attachmentLock) {
                attachmentIndex.entries.removeAll { it.value.sourceKey !in activeKeys }
            }
        }
        return sources
    }

    suspend fun requestRefresh(sourceKey: String? = null) {
        val sources = syncDeclaredSources().let { declared ->
            if (sourceKey == null) declared else declared.filter { it.key == sourceKey }
        }
        val refreshable = sources.filter { !it.handlers.refresh.isNullOrBlank() }
        if (refreshable.isEmpty()) return

        coroutineScope {
            refreshable.map { source ->
                async {
                    val handler = source.handlers.refresh ?: return@async
                    val sourceId = localIdOf(source)
                    store.setLoading(source.pluginId, sourceId, true)
                    store.setError(source.pluginId, sourceId, null)
                    try {
                        val result = runtimeManager.invoke(
                            pluginId = source.pluginId,
                            version = source.pluginVersion,
                            runtime = source.runtime,
                            handler = handler,
                            args = buildJsonObject {
                                put("sourceId", sourceId)
                                put("sourceKey", source.key)
                            },
                            method = SESSIONS_INVOKE_METHOD
                        )
                        val obj = result as? JsonObject
                        val rawSessions = (obj?.get("sessions") ?: obj?.get("items")) as? JsonArray
                        if (rawSessions != null) {
                            val parsed = rawSessions.mapIndexedNotNull { index, element ->
                                val itemObj = element as? JsonObject ?: return@mapIndexedNotNull null
                                ExternalSessionHostService.parseSummaryObject(
                                    obj = itemObj,
                                    index = index,
                                    sourceKey = source.key,
                                    sourceTitle = source.title,
                                    pluginId = source.pluginId,
                                    pluginName = source.pluginName,
                                    pluginVersion = source.pluginVersion
                                )
                            }
                            store.replaceAll(source.pluginId, sourceId, parsed)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        FileLogger.w(TAG, "[${source.key}] refresh failed", e)
                        store.setError(source.pluginId, sourceId, e.message ?: "Refresh failed")
                    } finally {
                        store.setLoading(source.pluginId, sourceId, false)
                    }
                }
            }.awaitAll()
        }
    }

    suspend fun readMessages(
        sourceKey: String,
        sessionId: String,
        cursor: JsonElement? = null,
        maxMessages: Int = DEFAULT_MAX_MESSAGES
    ): ExternalSessionPage {
        val source = requireSource(sourceKey)
        val rawSessionId = stripCompositePrefix(source.key, sessionId)
        val result = runtimeManager.invoke(
            pluginId = source.pluginId,
            version = source.pluginVersion,
            runtime = source.runtime,
            handler = source.handlers.readMessages,
            args = buildJsonObject {
                put("sourceId", localIdOf(source))
                put("sourceKey", source.key)
                put("sessionId", rawSessionId)
                cursor?.let { put("cursor", it) }
                put("maxMessages", maxMessages)
            },
            method = SESSIONS_INVOKE_METHOD
        )
        val page = parsePage(result, source)
        rememberAttachments(source, rawSessionId, page.messages)
        return page
    }

    /** 该来源是否提供历史附件读取；未声明时 UI 保持文本降级。 */
    fun supportsAttachmentRead(sourceKey: String): Boolean {
        val source = store.findSource(sourceKey) ?: runCatching { syncDeclaredSources() }.getOrNull()
            ?.firstOrNull { it.key == sourceKey }
        return !source?.handlers?.readAttachment.isNullOrBlank()
    }

    /**
     * 按块读取已加载历史消息中的附件。只接受当前来源、当前会话与已登记的消息附件身份；
     * 不接受插件给出的 path / url，也不将失败写进聊天历史。
     */
    suspend fun readAttachment(
        sourceKey: String,
        sessionId: String,
        messageId: String,
        attachmentId: String,
        offset: Long = 0L,
        maxBytes: Int = MAX_ATTACHMENT_CHUNK_BYTES
    ): ExternalAttachmentChunk {
        val source = requireSource(sourceKey)
        val rawSessionId = stripCompositePrefix(source.key, sessionId)
        if (!isSessionRegistered(source, rawSessionId)) {
            throw PluginHostException("ATTACHMENT_NOT_FOUND", "attachment is not registered")
        }
        val handler = source.handlers.readAttachment
            ?: throw PluginHostException("UNSUPPORTED_OPERATION", "readAttachment is not supported: ${source.key}")
        if (messageId.isBlank() || messageId.length > MAX_ID_CHARS) {
            throw PluginHostException("ATTACHMENT_NOT_FOUND", "attachment is not registered")
        }
        if (attachmentId.isBlank() || attachmentId.length > MAX_ID_CHARS) {
            throw PluginHostException("ATTACHMENT_NOT_FOUND", "attachment is not registered")
        }
        if (offset < 0) throw PluginHostException("PARAM_INVALID", "offset must be >= 0")
        val key = attachmentKey(source.key, rawSessionId, messageId, attachmentId)
        val identity = synchronized(attachmentLock) { attachmentIndex[key] }
            ?: throw PluginHostException("ATTACHMENT_NOT_FOUND", "attachment is not registered")
        if (identity.pluginId != source.pluginId) {
            throw PluginHostException("ATTACHMENT_NOT_FOUND", "attachment is not registered")
        }
        val chunkLimit = maxBytes.coerceIn(1, MAX_ATTACHMENT_CHUNK_BYTES)
        val result = runtimeManager.invoke(
            pluginId = source.pluginId,
            version = source.pluginVersion,
            runtime = source.runtime,
            handler = handler,
            args = buildJsonObject {
                put("sourceId", localIdOf(source))
                put("sourceKey", source.key)
                put("sessionId", rawSessionId)
                put("messageId", messageId)
                put("attachmentId", attachmentId)
                put("offset", offset)
                put("maxBytes", chunkLimit)
            },
            method = SESSIONS_INVOKE_METHOD,
            timeoutMs = ATTACHMENT_READ_TIMEOUT_MS
        )
        return parseAttachmentChunk(result, identity, offset, chunkLimit)
    }

    /**
     * 被动订阅已登记的外部会话增量。仅走二进制 IPC（`sessions.invoke` 流），
     * 不可用时由调用方按 [ExternalSessionWatchProtocol.shouldFallBackToHistory] 退回历史分页。
     * 每个块都重新校验来源归属与插件激活态，停用/撤权后的迟到块不会进入 UI。
     */
    fun watchMessages(
        sourceKey: String,
        sessionId: String,
        afterCursor: JsonElement? = null
    ): Flow<ExternalSessionWatchEvent> = flow {
        val source = requireSource(sourceKey)
        val handler = source.handlers.watchMessages
            ?: throw PluginHostException("UNSUPPORTED_OPERATION", "watchMessages is not supported: ${source.key}")
        val rawSessionId = stripCompositePrefix(source.key, sessionId)
        runtimeManager.openBinaryStream(
            pluginId = source.pluginId,
            version = source.pluginVersion,
            runtime = source.runtime,
            handler = handler,
            args = ExternalSessionWatchProtocol.buildArgs(
                sourceId = localIdOf(source),
                sourceKey = source.key,
                sessionId = rawSessionId,
                afterCursor = afterCursor
            ),
            method = ExternalSessionWatchProtocol.METHOD,
            timeoutMs = WATCH_TIMEOUT_MS
        ).collect { chunk ->
            if (!isSourceActive(source) || !isSessionRegistered(source, rawSessionId)) {
                throw PluginProcessException(
                    "SESSION_SOURCE_INVALID",
                    "[${source.key}] 外部会话已移除或不再属于当前来源"
                )
            }
            when (val parsed = ExternalSessionWatchProtocol.parseChunk(chunk, watchMessageDecoder)) {
                is ExternalSessionWatchParseResult.Event -> emit(parsed.event)
                is ExternalSessionWatchParseResult.Ignored -> {
                    if (parsed.ignoredReason !in SILENT_WATCH_IGNORES) {
                        FileLogger.w(TAG, "[${source.key}] 忽略订阅块: ${parsed.ignoredReason}")
                    }
                }
            }
        }
    }

    /**
     * 被动订阅消息只有在调用方确认来源、会话与 epoch 仍有效后调用，避免过期事件
     * 覆盖当前附件授权索引；来源身份由宿主重新绑定，不信任事件自带字段。
     */
    fun registerWatchAttachments(
        sourceKey: String,
        sessionId: String,
        messages: List<ExternalSessionMessage>
    ) {
        if (messages.isEmpty()) return
        val source = store.findSource(sourceKey) ?: return
        if (!isSourceActive(source)) return
        val rawSessionId = stripCompositePrefix(source.key, sessionId)
        if (!isSessionRegistered(source, rawSessionId)) return
        rememberAttachments(source, rawSessionId, messages)
    }

    /**
     * 调用来源的 `createSession`。返回 null 表示插件不接管（`handled: false`、`session` 缺失或为 null）；
     * 插件抛错原样向上传递，由调用方决定是否提示。
     */
    suspend fun createSession(
        sourceKey: String,
        title: String? = null,
        workspaceId: String? = null
    ): ExternalSessionSummary? {
        val source = requireSource(sourceKey)
        val handler = source.handlers.createSession
            ?: throw PluginHostException("UNSUPPORTED_OPERATION", "createSession is not supported: ${source.key}")
        val result = runtimeManager.invoke(
            pluginId = source.pluginId,
            version = source.pluginVersion,
            runtime = source.runtime,
            handler = handler,
            args = buildJsonObject {
                put("sourceId", localIdOf(source))
                put("sourceKey", source.key)
                workspaceId?.trim()?.takeIf { it.isNotEmpty() }?.let { put("workspaceId", it) }
                title?.trim()?.takeIf { it.isNotEmpty() }?.let { put("title", it) }
            },
            method = SESSIONS_INVOKE_METHOD
        )
        val obj = result as? JsonObject
            ?: throw PluginHostException("SESSION_SOURCE_INVALID", "createSession must return an object")
        val sessionObj = parseCreatedSessionObject(obj) ?: return null
        val summary = ExternalSessionHostService.parseSummaryObject(
            obj = sessionObj,
            sourceKey = source.key,
            sourceTitle = source.title,
            pluginId = source.pluginId,
            pluginName = source.pluginName,
            pluginVersion = source.pluginVersion
        )
        store.upsert(source.pluginId, localIdOf(source), listOf(summary))
        return summary
    }

    /**
     * 在插件注册的工作区里新建会话：只问该执行后端所属插件下声明了 `createSession` 的来源，
     * 已有会话落在该工作区的来源优先；全部不接管时返回 null，由调用方走本地新建。
     */
    suspend fun createSessionInWorkspace(
        backendInstanceId: String,
        workspaceId: String,
        title: String? = null
    ): ExternalSessionSummary? {
        val declared = syncDeclaredSources()
        val pluginId = pluginManager.plugins.value
            .filter { it.isActive }
            .firstOrNull { plugin -> plugin.content.executionBackends.any { it.key == backendInstanceId } }
            ?.id
            ?: return null
        val sources = declared
            .filter { it.pluginId == pluginId && !it.handlers.createSession.isNullOrBlank() }
            .sortedByDescending { source -> store.hasSessionIn(source.key, backendInstanceId, workspaceId) }
        for (source in sources) {
            val created = createSession(source.key, title, workspaceId) ?: continue
            return created
        }
        return null
    }

    /** `{session: {...}}` 或平铺的摘要表示接管；`handled: false`、`session` 缺失/null 且无 `sessionId` 表示不接管。 */
    private fun parseCreatedSessionObject(obj: JsonObject): JsonObject? {
        if (obj["handled"]?.booleanVal() == false) return null
        val session = obj["session"]
        if (session != null && session !is JsonNull) {
            return session as? JsonObject
                ?: throw PluginHostException("SESSION_SOURCE_INVALID", "createSession session must be an object")
        }
        return obj.takeIf { !it["sessionId"]?.stringVal().isNullOrBlank() }
    }

    suspend fun deleteSession(sourceKey: String, sessionId: String): Boolean {
        val source = requireSource(sourceKey)
        val handler = source.handlers.deleteSession
            ?: throw PluginHostException("UNSUPPORTED_OPERATION", "deleteSession is not supported: ${source.key}")
        val rawSessionId = stripCompositePrefix(source.key, sessionId)
        val result = runtimeManager.invoke(
            pluginId = source.pluginId,
            version = source.pluginVersion,
            runtime = source.runtime,
            handler = handler,
            args = buildJsonObject {
                put("sourceId", localIdOf(source))
                put("sourceKey", source.key)
                put("sessionId", rawSessionId)
            },
            method = SESSIONS_INVOKE_METHOD
        )
        val obj = result as? JsonObject
        val ok = obj?.get("ok")?.booleanVal()
            ?: obj?.get("deleted")?.booleanVal()
            ?: true
        if (ok) {
            store.remove(source.pluginId, localIdOf(source), listOf(rawSessionId))
        }
        return ok
    }

    suspend fun renameSession(
        sourceKey: String,
        sessionId: String,
        title: String
    ): ExternalSessionSummary? {
        val source = requireSource(sourceKey)
        val handler = source.handlers.renameSession
            ?: throw PluginHostException("UNSUPPORTED_OPERATION", "renameSession is not supported: ${source.key}")
        val rawSessionId = stripCompositePrefix(source.key, sessionId)
        val result = runtimeManager.invoke(
            pluginId = source.pluginId,
            version = source.pluginVersion,
            runtime = source.runtime,
            handler = handler,
            args = buildJsonObject {
                put("sourceId", localIdOf(source))
                put("sourceKey", source.key)
                put("sessionId", rawSessionId)
                put("title", title)
            },
            method = SESSIONS_INVOKE_METHOD
        )
        val obj = result as? JsonObject
        val sessionObj = obj?.get("session") as? JsonObject
        val resolvedTitle = sessionObj?.get("title")?.stringVal()
            ?: obj?.get("title")?.stringVal()
            ?: title
        val resolvedUpdatedAt = sessionObj?.get("updatedAt")?.longVal()
            ?: obj?.get("updatedAt")?.longVal()
        val compositeId = ExternalSessionSummary.compositeId(source.key, rawSessionId)
        if (store.findSession(compositeId) != null) {
            store.updateSummary(source.key, rawSessionId) { current ->
                current.copy(
                    title = resolvedTitle,
                    updatedAt = resolvedUpdatedAt ?: current.updatedAt
                )
            }
        } else if (sessionObj != null) {
            val summary = ExternalSessionHostService.parseSummaryObject(
                obj = sessionObj,
                sourceKey = source.key,
                sourceTitle = source.title,
                pluginId = source.pluginId,
                pluginName = source.pluginName,
                pluginVersion = source.pluginVersion
            )
            store.upsert(source.pluginId, localIdOf(source), listOf(summary))
        }
        return store.findSession(compositeId)
    }

    suspend fun pinSession(
        sourceKey: String,
        sessionId: String,
        pinned: Boolean
    ): ExternalSessionSummary? {
        val source = requireSource(sourceKey)
        val handler = source.handlers.pinSession
            ?: throw PluginHostException("UNSUPPORTED_OPERATION", "pinSession is not supported: ${source.key}")
        val rawSessionId = stripCompositePrefix(source.key, sessionId)
        val result = runtimeManager.invoke(
            pluginId = source.pluginId,
            version = source.pluginVersion,
            runtime = source.runtime,
            handler = handler,
            args = buildJsonObject {
                put("sourceId", localIdOf(source))
                put("sourceKey", source.key)
                put("sessionId", rawSessionId)
                put("pinned", pinned)
                put("isPinned", pinned)
            },
            method = SESSIONS_INVOKE_METHOD
        )
        val obj = result as? JsonObject
        val sessionObj = obj?.get("session") as? JsonObject
        val resolvedPinned = sessionObj?.get("isPinned")?.booleanVal()
            ?: sessionObj?.get("pinned")?.booleanVal()
            ?: obj?.get("isPinned")?.booleanVal()
            ?: obj?.get("pinned")?.booleanVal()
            ?: pinned
        val compositeId = ExternalSessionSummary.compositeId(source.key, rawSessionId)
        if (store.findSession(compositeId) != null) {
            store.updateSummary(source.key, rawSessionId) { current ->
                current.copy(isPinned = resolvedPinned)
            }
        } else if (sessionObj != null) {
            val summary = ExternalSessionHostService.parseSummaryObject(
                obj = sessionObj,
                sourceKey = source.key,
                sourceTitle = source.title,
                pluginId = source.pluginId,
                pluginName = source.pluginName,
                pluginVersion = source.pluginVersion
            )
            store.upsert(source.pluginId, localIdOf(source), listOf(summary))
        }
        return store.findSession(compositeId)
    }

    private fun isSourceActive(source: ExternalSessionSource): Boolean =
        pluginManager.plugins.value.any { it.id == source.pluginId && it.isActive } &&
            store.findSource(source.key)?.runtime == source.runtime

    /** 会话摘要被来源移除或改挂到别的来源后，不再接收旧正文/登记旧附件。 */
    private fun isSessionRegistered(source: ExternalSessionSource, rawSessionId: String): Boolean {
        val current = store.findSession(ExternalSessionSummary.compositeId(source.key, rawSessionId))
            ?: return false
        return current.pluginId == source.pluginId && current.sourceKey == source.key
    }

    private fun requireSource(sourceKey: String): ExternalSessionSource {
        store.findSource(sourceKey)?.let { return it }
        syncDeclaredSources()
        return store.findSource(sourceKey)
            ?: throw PluginHostException("SESSION_SOURCE_NOT_FOUND", "external session source not found: $sourceKey")
    }

    private fun localIdOf(source: ExternalSessionSource): String {
        val prefix = "${source.pluginId}:"
        return if (source.key.startsWith(prefix)) source.key.removePrefix(prefix) else source.key
    }

    private fun stripCompositePrefix(sourceKey: String, sessionId: String): String {
        val prefix = "$sourceKey|"
        return if (sessionId.startsWith(prefix)) sessionId.removePrefix(prefix) else sessionId
    }

    private fun parsePage(element: JsonElement, source: ExternalSessionSource): ExternalSessionPage {
        val obj = element as? JsonObject
            ?: throw PluginHostException("SESSION_SOURCE_INVALID", "readMessages must return an object")
        val session = (obj["session"] as? JsonObject)?.let { sessionObj ->
            ExternalSessionHostService.parseSummaryObject(
                obj = sessionObj,
                sourceKey = source.key,
                sourceTitle = source.title,
                pluginId = source.pluginId,
                pluginName = source.pluginName,
                pluginVersion = source.pluginVersion
            )
        }
        val rawMessages = obj["messages"] as? JsonArray ?: JsonArray(emptyList())
        val messages = rawMessages.mapIndexedNotNull { index, msgElement ->
            val msgObj = msgElement as? JsonObject ?: return@mapIndexedNotNull null
            parseMessage(msgObj, index)
        }
        val nextCursor = obj["nextCursor"]
        val watchCursor = ExternalSessionWatchProtocol.readWatchCursor(obj)
        val hasMore = obj["hasMore"]?.booleanVal() ?: (nextCursor != null && nextCursor != JsonNull)
        return ExternalSessionPage(
            session = session,
            messages = messages,
            nextCursor = nextCursor,
            watchCursor = watchCursor,
            hasMore = hasMore
        )
    }

    private fun rememberAttachments(
        source: ExternalSessionSource,
        rawSessionId: String,
        messages: List<ExternalSessionMessage>
    ) {
        if (source.handlers.readAttachment.isNullOrBlank()) return
        synchronized(attachmentLock) {
            for (message in messages) {
                message.blocks.filterIsInstance<ExternalMessageBlock.Attachment>().forEach { block ->
                    val attachmentId = block.id?.trim()?.takeIf { it.isNotEmpty() } ?: return@forEach
                    if (attachmentId.length > MAX_ID_CHARS) return@forEach
                    val key = attachmentKey(source.key, rawSessionId, message.id, attachmentId)
                    attachmentIndex[key] = AttachmentIdentity(
                        pluginId = source.pluginId,
                        sourceKey = source.key,
                        sessionId = rawSessionId,
                        messageId = message.id,
                        attachmentId = attachmentId,
                        mimeType = block.mimeType,
                        size = block.size ?: 0L
                    )
                }
            }
        }
    }

    private fun parseAttachmentChunk(
        element: JsonElement,
        identity: AttachmentIdentity,
        requestOffset: Long,
        maxBytes: Int
    ): ExternalAttachmentChunk {
        val obj = element as? JsonObject
            ?: throw PluginHostException("ATTACHMENT_INVALID", "readAttachment must return an object")
        val raw = obj["data"]?.stringVal()
            ?: obj["base64"]?.stringVal()
            ?: obj["contentBase64"]?.stringVal()
            ?: throw PluginHostException("ATTACHMENT_INVALID", "readAttachment data is missing")
        val bytes = try {
            java.util.Base64.getDecoder().decode(raw)
        } catch (e: IllegalArgumentException) {
            throw PluginHostException("ATTACHMENT_INVALID", "readAttachment data is not valid Base64")
        }
        if (bytes.size > maxBytes) {
            throw PluginHostException("ATTACHMENT_INVALID", "readAttachment returned more than requested")
        }
        val returnedOffset = obj["offset"]?.longVal() ?: requestOffset
        if (returnedOffset != requestOffset) {
            throw PluginHostException("ATTACHMENT_INVALID", "readAttachment offset mismatch")
        }
        val totalSize = obj["size"]?.longVal() ?: obj["totalBytes"]?.longVal() ?: identity.size
        if (totalSize < 0 || totalSize > MAX_ATTACHMENT_BYTES) {
            throw PluginHostException("ATTACHMENT_TOO_LARGE", "attachment exceeds the size limit")
        }
        val eof = obj["eof"]?.booleanVal()
            ?: (totalSize > 0L && requestOffset + bytes.size >= totalSize)
        val end = requestOffset + bytes.size
        if (totalSize > 0L && end > totalSize) {
            throw PluginHostException("ATTACHMENT_INVALID", "readAttachment exceeds declared size")
        }
        if (eof) {
            if (totalSize > 0L && end != totalSize) {
                throw PluginHostException("ATTACHMENT_INVALID", "readAttachment ended before declared size")
            }
        } else {
            if (bytes.isEmpty()) {
                throw PluginHostException("ATTACHMENT_INVALID", "readAttachment returned an empty non-final chunk")
            }
            if (totalSize > 0L && end >= totalSize) {
                throw PluginHostException("ATTACHMENT_INVALID", "readAttachment must mark the final chunk as eof")
            }
        }
        val mimeType = (obj["mimeType"]?.stringVal() ?: identity.mimeType)
            .trim().take(MAX_MIME_CHARS)
        return ExternalAttachmentChunk(
            data = bytes,
            offset = requestOffset,
            size = totalSize,
            eof = eof,
            mimeType = mimeType.ifBlank { null }
        )
    }

    private fun attachmentKey(
        sourceKey: String,
        sessionId: String,
        messageId: String,
        attachmentId: String
    ): String = "$sourceKey\u0000$sessionId\u0000$messageId\u0000$attachmentId"

    private fun parseMessage(obj: JsonObject, index: Int): ExternalSessionMessage {
        val id = obj["id"]?.stringVal() ?: "msg-$index"
        val role = obj["role"]?.stringVal() ?: "assistant"
        val timestamp = obj["createdAt"]?.longVal() ?: 0L
        val rawBlocks = obj["blocks"] as? JsonArray
        val blocks = if (rawBlocks != null) {
            rawBlocks.mapNotNull { blockElement ->
                val blockObj = blockElement as? JsonObject ?: return@mapNotNull null
                parseBlock(blockObj)
            }
        } else {
            buildList {
                obj["reasoning"]?.stringVal()?.takeIf { it.isNotEmpty() }?.let {
                    add(ExternalMessageBlock.Reasoning(text = it, signature = obj["signature"]?.stringVal()))
                }
                val text = obj["content"]?.stringVal() ?: obj["text"]?.stringVal()
                if (!text.isNullOrEmpty()) {
                    add(ExternalMessageBlock.Text(text = text))
                }
                val toolCalls = obj["toolCalls"] as? JsonArray
                toolCalls?.forEach { tc ->
                    val tcObj = tc as? JsonObject ?: return@forEach
                    add(
                        ExternalMessageBlock.Tool(
                            id = tcObj["id"]?.stringVal().orEmpty(),
                            name = tcObj["name"]?.stringVal() ?: "tool",
                            arguments = elementToText(tcObj["arguments"]),
                            result = tcObj["result"]?.let(::elementToText),
                            isError = tcObj["isError"]?.booleanVal() ?: false,
                            status = tcObj["status"]?.stringVal().orEmpty()
                        )
                    )
                }
            }
        }
        return ExternalSessionMessage(
            id = id,
            role = role,
            blocks = blocks,
            timestamp = timestamp,
            usage = parseUsage(obj)
        )
    }

    /** 消息级用量：`usage: {input, output, cachedInput}` 或平铺的 `inputTokens/outputTokens/cachedInputTokens`。 */
    private fun parseUsage(obj: JsonObject): ExternalSessionUsage? {
        val usageObj = obj["usage"] as? JsonObject
        fun Int?.orZero(): Int = this ?: 0
        val input = (usageObj?.get("input") ?: obj["inputTokens"])?.intVal()
        val output = (usageObj?.get("output") ?: obj["outputTokens"])?.intVal()
        if (input == null && output == null) return null
        return ExternalSessionUsage(
            inputTokens = input.orZero(),
            outputTokens = output.orZero(),
            cachedInputTokens = (usageObj?.get("cachedInput") ?: obj["cachedInputTokens"])?.intVal().orZero()
        )
    }

    private fun parseBlock(obj: JsonObject): ExternalMessageBlock? {
        return when (obj["type"]?.stringVal()?.lowercase(Locale.ROOT)) {
            "text" -> ExternalMessageBlock.Text(
                text = obj["text"]?.stringVal() ?: obj["content"]?.stringVal().orEmpty()
            )
            "reasoning", "thinking" -> ExternalMessageBlock.Reasoning(
                text = obj["text"]?.stringVal() ?: obj["content"]?.stringVal().orEmpty(),
                signature = obj["signature"]?.stringVal()
            )
            "tool", "tool_call", "toolcall" -> ExternalMessageBlock.Tool(
                id = obj["id"]?.stringVal() ?: obj["callId"]?.stringVal().orEmpty(),
                name = obj["name"]?.stringVal() ?: obj["toolName"]?.stringVal() ?: "tool",
                arguments = elementToText(obj["arguments"] ?: obj["args"]),
                result = (obj["result"] ?: obj["output"])?.takeUnless { it is JsonNull }?.let(::elementToText),
                isError = obj["isError"]?.booleanVal() ?: false,
                status = obj["status"]?.stringVal().orEmpty()
            )
            "attachment", "file", "image" -> ExternalMessageBlock.Attachment(
                name = obj["name"]?.stringVal() ?: obj["fileName"]?.stringVal().orEmpty(),
                mimeType = obj["mimeType"]?.stringVal() ?: obj["mime"]?.stringVal().orEmpty(),
                path = obj["path"]?.stringVal(),
                url = obj["url"]?.stringVal(),
                size = obj["size"]?.longVal(),
                id = obj["id"]?.stringVal() ?: obj["attachmentId"]?.stringVal(),
                isImage = obj["type"]?.stringVal()?.equals("image", ignoreCase = true) == true ||
                    (obj["mimeType"]?.stringVal() ?: obj["mime"]?.stringVal())
                        ?.startsWith("image/", ignoreCase = true) == true
            )
            "notice", "system", "info" -> ExternalMessageBlock.Notice(
                text = obj["text"]?.stringVal() ?: obj["content"]?.stringVal()
                    ?: obj["message"]?.stringVal().orEmpty(),
                level = obj["level"]?.stringVal() ?: "info"
            )
            else -> {
                val fallback = obj["text"]?.stringVal() ?: obj["content"]?.stringVal()
                fallback?.let { ExternalMessageBlock.Text(it) }
            }
        }
    }

    private companion object {
        const val TAG = "ExternalSessionService"
        const val SESSIONS_INVOKE_METHOD = "sessions.invoke"
        const val DEFAULT_MAX_MESSAGES = 50
        const val MAX_TRACKED_ATTACHMENTS = 1024
        const val MAX_ATTACHMENT_CHUNK_BYTES = 256 * 1024
        const val MAX_ATTACHMENT_BYTES = 32L * 1024 * 1024
        const val MAX_ID_CHARS = 256
        const val MAX_MIME_CHARS = 120
        const val ATTACHMENT_READ_TIMEOUT_MS = 30_000L
        const val WATCH_TIMEOUT_MS = 10 * 60_000L
        val SILENT_WATCH_IGNORES = setOf("terminal", "empty")

        fun JsonElement.stringVal(): String? =
            (this as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

        fun JsonElement.booleanVal(): Boolean? =
            (this as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull

        fun JsonElement.longVal(): Long? =
            (this as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull

        fun elementToText(element: JsonElement?): String = when (element) {
            null, JsonNull -> ""
            is JsonPrimitive -> element.contentOrNull ?: element.toString()
            else -> element.toString()
        }
    }
}
