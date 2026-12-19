package com.aicode.feature.plugin.runtime

import com.aicode.feature.agent.domain.tool.question.PendingUserQuestion
import com.aicode.feature.agent.domain.tool.question.QuestionItem
import com.aicode.feature.agent.domain.tool.question.QuestionOption
import com.aicode.feature.agent.domain.tool.question.SingleAnswer
import com.aicode.feature.agent.domain.tool.question.UserQuestionAnswer
import com.aicode.feature.plugin.domain.InstalledPlugin
import com.aicode.feature.plugin.domain.PluginHostException
import com.aicode.feature.plugin.domain.PluginHostPaths
import com.aicode.feature.plugin.domain.PluginManager
import com.aicode.feature.agent.domain.session.external.ExternalSessionSummary
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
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
 * 待回答的外部会话结构化问题。[id] 是宿主生成的不透明本地 id；页面只应使用它提交答案，
 * 插件传入的 requestId 只用于进程侧的幂等判定。
 */
data class PendingExternalQuestion(
    val id: String,
    val pluginId: String,
    val pluginName: String,
    /** 外部会话 composite id：`sourceKey|sessionId`。 */
    val sessionId: String,
    val questions: List<QuestionItem>
) {
    fun toPendingUserQuestion(): PendingUserQuestion =
        PendingUserQuestion(id = id, questions = questions, sessionId = sessionId)
}

/**
 * 外部会话的原生结构化问答，仅服务插件已登记的外部会话，不经过本机
 * `AskUserQuestionManager` 的全局 mutex。
 */
@Singleton
class ExternalSessionQuestionService @Inject constructor(
    private val pluginManager: PluginManager,
    private val store: ExternalSessionStore
) {

    private data class RequestKey(
        val pluginId: String,
        val sessionId: String,
        val requestId: String
    )

    private data class PluginGeneration(
        val version: String,
        val installRevision: String?,
        val installedAt: Long,
        val archiveSha256: String
    )

    private enum class QuestionStatus(val wire: String) {
        ANSWERED("answered"),
        DISMISSED("dismissed"),
        CANCELLED("cancelled"),
        TIMEOUT("timeout")
    }

    private data class Outcome(
        val status: QuestionStatus,
        val answers: List<SingleAnswer> = emptyList(),
        val reason: String? = null
    )

    /** [applied] 表示本次调用真的把该请求从待答推进到终态。 */
    private data class Completion(val outcome: Outcome, val applied: Boolean)

    private class Entry(
        val localId: String,
        val key: RequestKey,
        val pluginId: String,
        val pluginName: String,
        val sessionId: String,
        val questions: List<QuestionItem>,
        val pluginGeneration: PluginGeneration,
        val sessionBackendId: String?,
        val sessionWorkspaceId: String?,
        val decision: CompletableDeferred<Outcome>
    ) {
        var outcome: Outcome? = null

        fun toPublic(): PendingExternalQuestion = PendingExternalQuestion(
            id = localId,
            pluginId = pluginId,
            pluginName = pluginName,
            sessionId = sessionId,
            questions = questions
        )
    }

    private class Completed(
        val key: RequestKey,
        val status: QuestionStatus,
        val reason: String?,
        val completedAt: Long
    )

    private val lock = Any()
    private val pendingById = LinkedHashMap<String, Entry>()
    private val pendingByKey = HashMap<RequestKey, Entry>()
    private val pendingBySession = HashMap<String, Entry>()
    private val completedByKey = LinkedHashMap<RequestKey, Completed>()

    private val _pendingQuestions = MutableStateFlow<List<PendingExternalQuestion>>(emptyList())
    val pendingQuestions: StateFlow<List<PendingExternalQuestion>> = _pendingQuestions.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    init {
        // 会话集合或插件代际变化时主动撤销，不依赖上层每个删除/停用路径都记得回调。
        scope.launch { store.groups.collect { revokeMissingSessions() } }
        scope.launch { pluginManager.plugins.collect { revokeStalePlugins(it) } }
    }

    /** 当前选中外部会话应展示的待答问题；同一会话最多一个。 */
    fun pendingForSession(sessionId: String): PendingExternalQuestion? =
        _pendingQuestions.value.firstOrNull { it.sessionId == sessionId }

    /**
     * 插件进程侧发起问题并挂起等待用户回答。相同 requestId 在途时返回 `REQUEST_EXISTS`，
     * 完成后只保留有界终态，重试返回 `already_resolved`，不会再次出卡或重发答案。
     */
    suspend fun requestQuestion(pluginId: String, params: JsonObject): JsonElement {
        val plugin = requireActivePlugin(pluginId)
        val requestId = requireRequestId(params)
        val questions = parseQuestions(params["questions"])
        val timeoutMs = parseTimeoutMs(params)
        val session = resolveOwnedSession(plugin, params)
        val key = RequestKey(pluginId, session.id, requestId)

        var entry: Entry? = null
        var completed: Completed? = null
        synchronized(lock) {
            pruneCompletedLocked()
            if (pendingByKey[key] != null) {
                throw PluginHostException("REQUEST_EXISTS", "question request is already waiting: $requestId")
            }
            completed = completedByKey[key]
            if (completed == null) {
                if (pendingBySession[session.id] != null) {
                    throw PluginHostException(
                        "QUESTION_PENDING",
                        "another question is already pending for this session"
                    )
                }
                if (pendingById.size >= MAX_PENDING_TOTAL) {
                    throw PluginHostException("QUESTION_LIMIT", "too many pending questions")
                }
                val newEntry = Entry(
                    localId = LOCAL_ID_PREFIX + UUID.randomUUID(),
                    key = key,
                    pluginId = pluginId,
                    pluginName = session.pluginName.ifBlank { pluginId },
                    sessionId = session.id,
                    questions = questions,
                    pluginGeneration = plugin.generation(),
                    sessionBackendId = session.backendId,
                    sessionWorkspaceId = session.workspaceId,
                    decision = CompletableDeferred()
                )
                pendingById[newEntry.localId] = newEntry
                pendingByKey[key] = newEntry
                pendingBySession[session.id] = newEntry
                publishPendingLocked()
                entry = newEntry
            }
        }

        completed?.let { return alreadyResolvedJson(it) }
        val target = entry
            ?: throw PluginHostException("INTERNAL_ERROR", "question request was not registered")

        try {
            val outcome = withTimeoutOrNull(timeoutMs) { target.decision.await() }
                ?: completeEntry(target, Outcome(QuestionStatus.TIMEOUT))
            return questionResultJson(target.key, outcome)
        } catch (e: CancellationException) {
            completeEntry(target, Outcome(QuestionStatus.CANCELLED, reason = REASON_REQUEST_CANCELLED))
            throw e
        }
    }

    /**
     * 插件侧撤回问题。已答/已超时的问题不会被取消覆盖；重复撤回只返回终态。
     */
    suspend fun cancelQuestion(pluginId: String, params: JsonObject): JsonElement {
        val plugin = requireActivePlugin(pluginId)
        val requestId = requireRequestId(params)
        val session = resolveOwnedSession(plugin, params)
        val key = RequestKey(pluginId, session.id, requestId)

        val (status, cancelled) = synchronized(lock) {
            pruneCompletedLocked()
            val pending = pendingByKey[key]
            if (pending != null) {
                val completion = completeEntryLocked(
                    pending,
                    Outcome(QuestionStatus.CANCELLED, reason = REASON_REMOTE_CANCEL)
                )
                completion.outcome.status to completion.applied
            } else {
                completedByKey[key]?.status to false
            }
        }

        return buildJsonObject {
            put("requestId", requestId)
            put("sessionId", session.id)
            if (status == null) {
                put("status", "not_found")
            } else {
                put("status", status.wire)
            }
            put("cancelled", cancelled)
        }
    }

    /**
     * UI 侧提交答案。[pendingId] 是本地不透明 id；[selectedSessionId] 必须是当前选中的
     * 外部会话 composite id。提交时重新校验安装代际、会话 backend/workspace 与来源归属。
     */
    fun resolve(pendingId: String, selectedSessionId: String, answer: UserQuestionAnswer): Boolean {
        val entry = synchronized(lock) { pendingById[pendingId] } ?: return false
        if (entry.sessionId != selectedSessionId) return false
        if (!ensureOwnershipAtSubmission(entry)) return false
        val outcome = validateAnswer(entry.questions, answer) ?: return false
        val resolved = completeEntry(entry, outcome)
        return resolved.status == QuestionStatus.ANSWERED || resolved.status == QuestionStatus.DISMISSED
    }

    /** 按当前会话集合撤销已消失会话的问题；适合 sessions.remove / replaceAll 后调用。 */
    fun revokeMissingSessions(reason: String = REASON_SESSION_LOST) {
        val valid = store.groups.value
            .flatMap { it.sessions }
            .mapTo(HashSet()) { it.id }
        synchronized(lock) {
            val missing = pendingById.values.filter { it.sessionId !in valid }
            missing.forEach { completeEntryLocked(it, Outcome(QuestionStatus.CANCELLED, reason = reason)) }
            completedByKey.entries.removeAll { it.key.sessionId !in valid }
            publishPendingLocked()
        }
    }

    /** 外部会话被删除、replaceAll 淘汰或来源注销时调用；[sessionId] 为 composite id。 */
    fun revokeSession(sessionId: String, reason: String = REASON_SESSION_LOST) {
        synchronized(lock) {
            val entries = pendingById.values.filter { it.sessionId == sessionId }
            entries.forEach { completeEntryLocked(it, Outcome(QuestionStatus.CANCELLED, reason = reason)) }
            completedByKey.entries.removeAll { it.key.sessionId == sessionId }
            publishPendingLocked()
        }
    }

    private fun revokeStalePlugins(plugins: List<InstalledPlugin>) {
        val active = plugins.filter { it.isActive }.associateBy { it.id }
        synchronized(lock) {
            val stale = pendingById.values.filter { entry ->
                val plugin = active[entry.pluginId]
                plugin == null || plugin.generation() != entry.pluginGeneration
            }
            stale.forEach { entry ->
                val reason = if (active[entry.pluginId] == null) REASON_PLUGIN_INACTIVE else REASON_PLUGIN_CHANGED
                completeEntryLocked(entry, Outcome(QuestionStatus.CANCELLED, reason = reason))
            }
            completedByKey.entries.removeAll { it.key.pluginId !in active }
            publishPendingLocked()
        }
    }

    /** 插件停用/卸载或安装代际变化时调用；撤销该插件全部待答问题与终态缓存。 */
    fun revokePlugin(pluginId: String, reason: String = REASON_PLUGIN_INACTIVE) {
        synchronized(lock) {
            val entries = pendingById.values.filter { it.pluginId == pluginId }
            entries.forEach { completeEntryLocked(it, Outcome(QuestionStatus.CANCELLED, reason = reason)) }
            completedByKey.entries.removeAll { it.key.pluginId == pluginId }
            publishPendingLocked()
        }
    }

    private fun completeEntry(entry: Entry, outcome: Outcome): Outcome =
        synchronized(lock) { completeEntryLocked(entry, outcome).outcome }

    /**
     * 只有 pendingById / pendingByKey 仍指向同一个 Entry 时才删除并写终态；
     * 旧请求的迟到完成不能误删同 requestId 的下一代请求。
     */
    private fun completeEntryLocked(entry: Entry, outcome: Outcome): Completion {
        entry.outcome?.let { return Completion(it, applied = false) }
        entry.outcome = outcome
        val current = pendingById[entry.localId] === entry && pendingByKey[entry.key] === entry
        if (current) {
            pendingById.remove(entry.localId)
            pendingByKey.remove(entry.key)
            if (pendingBySession[entry.sessionId] === entry) {
                pendingBySession.remove(entry.sessionId)
            }
            completedByKey[entry.key] = Completed(
                key = entry.key,
                status = outcome.status,
                reason = outcome.reason,
                completedAt = System.currentTimeMillis()
            )
            trimCompletedLocked()
            publishPendingLocked()
        }
        entry.decision.complete(outcome)
        return Completion(outcome, applied = current)
    }

    private fun ensureOwnershipAtSubmission(entry: Entry): Boolean {
        pluginManager.ensureLoaded()
        val plugin = pluginManager.plugins.value.firstOrNull { it.id == entry.pluginId && it.isActive }
        if (plugin == null) {
            completeEntry(entry, Outcome(QuestionStatus.CANCELLED, reason = REASON_PLUGIN_INACTIVE))
            return false
        }
        if (plugin.generation() != entry.pluginGeneration) {
            completeEntry(entry, Outcome(QuestionStatus.CANCELLED, reason = REASON_PLUGIN_CHANGED))
            return false
        }
        val summary = store.findSession(entry.sessionId)
        val sameSession = summary != null &&
            summary.id == entry.sessionId &&
            summary.pluginId == entry.pluginId &&
            plugin.content.sessions.any { it.key == summary.sourceKey }
        if (!sameSession) {
            completeEntry(entry, Outcome(QuestionStatus.CANCELLED, reason = REASON_SESSION_LOST))
            return false
        }
        if (summary.backendId != entry.sessionBackendId || summary.workspaceId != entry.sessionWorkspaceId) {
            completeEntry(entry, Outcome(QuestionStatus.CANCELLED, reason = REASON_SESSION_CHANGED))
            return false
        }
        return true
    }

    private fun requireActivePlugin(pluginId: String): InstalledPlugin {
        pluginManager.ensureLoaded()
        return pluginManager.plugins.value.firstOrNull { it.id == pluginId && it.isActive }
            ?: throw PluginHostException("PLUGIN_INACTIVE", "plugin is not active: $pluginId")
    }

    private fun resolveOwnedSession(plugin: InstalledPlugin, params: JsonObject): ExternalSessionSummary {
        val requested = requireSessionId(params)
        if (!requested.contains('|')) {
            throw paramInvalid("sessionId must be a composite external session id")
        }
        val summary = store.findSession(requested)
            ?: throw PluginHostException("SESSION_NOT_FOUND", "session not found: $requested")
        return requireOwned(plugin, summary)
    }

    private fun requireOwned(plugin: InstalledPlugin, summary: ExternalSessionSummary): ExternalSessionSummary {
        if (summary.pluginId != plugin.id) {
            throw PluginHostException("SESSION_FORBIDDEN", "session does not belong to plugin ${plugin.id}")
        }
        if (summary.pluginVersion != plugin.record.version) {
            throw PluginHostException(
                "SESSION_FORBIDDEN",
                "session was registered by another plugin version"
            )
        }
        val source = plugin.content.sessions.firstOrNull { it.key == summary.sourceKey }
            ?: throw PluginHostException(
                "SESSION_FORBIDDEN",
                "session source is not declared by plugin ${plugin.id}"
            )
        if (summary.id != ExternalSessionSummary.compositeId(source.key, summary.sessionId)) {
            throw PluginHostException("SESSION_FORBIDDEN", "session source does not match its id")
        }
        return summary
    }

    private fun InstalledPlugin.generation(): PluginGeneration = PluginGeneration(
        version = record.version,
        installRevision = record.installRevision,
        installedAt = record.installedAt,
        archiveSha256 = record.archiveSha256
    )

    private fun parseQuestions(element: JsonElement?): List<QuestionItem> {
        val array = element as? JsonArray
            ?: throw paramInvalid("questions must be an array")
        if (array.isEmpty()) throw paramInvalid("questions must not be empty")
        if (array.size > MAX_QUESTIONS) throw paramInvalid("too many questions (max $MAX_QUESTIONS)")

        var totalChars = 0
        return array.mapIndexed { index, item ->
            val obj = item as? JsonObject
                ?: throw paramInvalid("questions[$index] must be an object")
            val path = "questions[$index]"
            val question = requireFieldString(obj, "question", path, MAX_QUESTION_CHARS)
            val header = optionalFieldString(obj, "header", path, MAX_HEADER_CHARS).orEmpty()
            val multiSelect = optionalFieldBoolean(obj, "multiSelect", path) ?: false
            val optionArray = obj["options"] as? JsonArray
                ?: throw paramInvalid("$path.options must be an array")
            if (optionArray.size !in MIN_OPTIONS..MAX_OPTIONS) {
                throw paramInvalid("$path.options must contain $MIN_OPTIONS-$MAX_OPTIONS items")
            }
            val labels = HashSet<String>(optionArray.size)
            val options = optionArray.mapIndexed { optionIndex, optionElement ->
                val optionObj = optionElement as? JsonObject
                    ?: throw paramInvalid("$path.options[$optionIndex] must be an object")
                val label = requireFieldString(
                    optionObj,
                    "label",
                    "$path.options[$optionIndex]",
                    MAX_OPTION_LABEL_CHARS
                )
                if (!labels.add(label)) {
                    throw paramInvalid("$path.options[$optionIndex].label is duplicated")
                }
                val description = optionalFieldString(
                    optionObj,
                    "description",
                    "$path.options[$optionIndex]",
                    MAX_OPTION_DESCRIPTION_CHARS
                ).orEmpty()
                totalChars += label.length + description.length
                QuestionOption(label = label, description = description)
            }
            totalChars += question.length + header.length
            if (totalChars > MAX_TOTAL_TEXT_CHARS) {
                throw paramInvalid("question text is too long")
            }
            QuestionItem(
                question = question,
                header = header,
                options = options,
                multiSelect = multiSelect
            )
        }
    }

    private fun validateAnswer(questions: List<QuestionItem>, answer: UserQuestionAnswer): Outcome? {
        if (answer.answers.isEmpty()) return Outcome(QuestionStatus.DISMISSED)
        if (answer.answers.size != questions.size) return null

        val validated = ArrayList<SingleAnswer>(questions.size)
        for ((index, question) in questions.withIndex()) {
            val item = answer.answers[index]
            if (item.question.trim() != question.question) return null
            val allowed = question.options.mapTo(HashSet()) { it.label }
            val selected = item.selected.map { it.trim() }
            if (selected.any { it !in allowed }) return null
            if (selected.size != selected.distinct().size) return null
            if (!question.multiSelect && selected.size > 1) return null
            val customText = item.customText?.trim()?.takeIf { it.isNotEmpty() }
            if (customText != null && customText.length > MAX_CUSTOM_ANSWER_CHARS) return null
            validated += SingleAnswer(
                question = question.question,
                selected = selected,
                customText = customText
            )
        }
        return Outcome(QuestionStatus.ANSWERED, validated)
    }

    private fun questionResultJson(key: RequestKey, outcome: Outcome): JsonObject = buildJsonObject {
        put("requestId", key.requestId)
        put("sessionId", key.sessionId)
        put("status", outcome.status.wire)
        when (outcome.status) {
            QuestionStatus.ANSWERED -> put("answers", JsonArray(outcome.answers.map { answer ->
                buildJsonObject {
                    put("question", answer.question)
                    put("selected", JsonArray(answer.selected.map { JsonPrimitive(it) }))
                    answer.customText?.let { put("customText", it) }
                }
            }))
            QuestionStatus.CANCELLED -> outcome.reason?.let { put("reason", it) }
            QuestionStatus.DISMISSED, QuestionStatus.TIMEOUT -> Unit
        }
    }

    private fun alreadyResolvedJson(completed: Completed): JsonObject = buildJsonObject {
        put("requestId", completed.key.requestId)
        put("sessionId", completed.key.sessionId)
        put("status", "already_resolved")
        put("previousStatus", completed.status.wire)
        completed.reason?.let { put("reason", it) }
    }

    private fun publishPendingLocked() {
        _pendingQuestions.value = pendingById.values.map { it.toPublic() }
    }

    private fun pruneCompletedLocked() {
        val now = System.currentTimeMillis()
        val iterator = completedByKey.entries.iterator()
        while (iterator.hasNext()) {
            if (now - iterator.next().value.completedAt > COMPLETED_RETENTION_MS) {
                iterator.remove()
            }
        }
    }

    private fun trimCompletedLocked() {
        pruneCompletedLocked()
        while (completedByKey.size > MAX_COMPLETED) {
            val oldest = completedByKey.keys.firstOrNull() ?: break
            completedByKey.remove(oldest)
        }
    }

    private fun requireRequestId(params: JsonObject): String {
        val value = PluginHostPaths.requireString(params, "requestId").trim()
        if (value.isEmpty()) throw paramInvalid("requestId must be a non-empty string")
        if (value.length > MAX_REQUEST_ID_CHARS) throw paramInvalid("requestId is too long")
        return value
    }

    private fun requireSessionId(params: JsonObject): String {
        val value = PluginHostPaths.requireString(params, "sessionId").trim()
        if (value.isEmpty()) throw paramInvalid("sessionId must be a non-empty string")
        if (value.length > MAX_SESSION_ID_CHARS) throw paramInvalid("sessionId is too long")
        return value
    }

    private fun parseTimeoutMs(params: JsonObject): Long {
        val raw = params["timeoutMs"] ?: return DEFAULT_TIMEOUT_MS
        val value = (raw as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
            ?: throw paramInvalid("timeoutMs must be a number")
        return value.coerceIn(MIN_TIMEOUT_MS, MAX_TIMEOUT_MS)
    }

    private fun requireFieldString(
        obj: JsonObject,
        key: String,
        path: String,
        maxChars: Int
    ): String {
        val value = (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()
        if (value.isNullOrEmpty()) throw paramInvalid("$path.$key must be a non-empty string")
        if (value.length > maxChars) throw paramInvalid("$path.$key is too long")
        return value
    }

    private fun optionalFieldString(
        obj: JsonObject,
        key: String,
        path: String,
        maxChars: Int
    ): String? {
        if (key !in obj) return null
        val raw = obj[key]
        if (raw is JsonNull) return null
        val value = (raw as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()
            ?: throw paramInvalid("$path.$key must be a string")
        if (value.length > maxChars) throw paramInvalid("$path.$key is too long")
        return value
    }

    private fun optionalFieldBoolean(obj: JsonObject, key: String, path: String): Boolean? {
        if (key !in obj) return null
        val raw = obj[key]
        if (raw is JsonNull) throw paramInvalid("$path.$key must be a boolean")
        return (raw as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
            ?: throw paramInvalid("$path.$key must be a boolean")
    }

    private fun paramInvalid(message: String): PluginHostException =
        PluginHostException("PARAM_INVALID", message)

    private companion object {
        const val MAX_QUESTIONS = 4
        const val MIN_OPTIONS = 2
        const val MAX_OPTIONS = 4
        const val MAX_QUESTION_CHARS = 4_000
        const val MAX_HEADER_CHARS = 64
        const val MAX_OPTION_LABEL_CHARS = 200
        const val MAX_OPTION_DESCRIPTION_CHARS = 1_000
        const val MAX_TOTAL_TEXT_CHARS = 32_000
        const val MAX_REQUEST_ID_CHARS = 200
        const val MAX_SESSION_ID_CHARS = 512
        const val MAX_CUSTOM_ANSWER_CHARS = 2_000
        const val MAX_PENDING_TOTAL = 16
        const val MAX_COMPLETED = 128
        const val COMPLETED_RETENTION_MS = 60_000L
        const val DEFAULT_TIMEOUT_MS = 300_000L
        const val MIN_TIMEOUT_MS = 5_000L
        const val MAX_TIMEOUT_MS = 600_000L
        const val LOCAL_ID_PREFIX = "extq-"

        const val REASON_REMOTE_CANCEL = "remote_cancel"
        const val REASON_REQUEST_CANCELLED = "request_cancelled"
        const val REASON_SESSION_LOST = "session_lost"
        const val REASON_SESSION_CHANGED = "session_changed"
        const val REASON_PLUGIN_INACTIVE = "plugin_inactive"
        const val REASON_PLUGIN_CHANGED = "plugin_changed"
    }
}