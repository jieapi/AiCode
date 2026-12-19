package com.aicode.feature.plugin.runtime

import com.aicode.feature.agent.domain.model.ChatDisplayText
import com.aicode.feature.agent.domain.session.ChatDisplayPort
import com.aicode.feature.plugin.data.PluginChatDisplayGrant
import com.aicode.feature.plugin.data.PluginChatDisplayPermissionRepository
import com.aicode.feature.plugin.data.matches
import com.aicode.feature.plugin.domain.PluginManager
import com.aicode.feature.plugin.domain.declaresChatDisplayTransform
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * 聊天显示转化的内存投影与缓存。
 *
 * 只服务本机原生聊天已经完成、可读的助手消息；调用前交给 [PluginHookDispatcher] 再次校验
 * 当前全部有效授权与实际安装实例。缓存、在途任务和界面映射都按当前会话隔离，并整份有效
 * 授权集合（任一插件的增删或安装实例变化）、插件停用/升级/重装或切会话时整体丢弃，避免把
 * 旧插件结果继续交给新插件或串到别的会话。
 *
 * 输入与输出大小由 dispatcher/transform 层限制；这里再限制缓存条数、总字符数、同时在途
 * 调用数与单条消息的失败重试（同一原文失败后保持原文，不反复打插件）。界面投影直接从同一份
 * 有界缓存生成，不会出现缓存已淘汰、展示 map 仍无限增长的第二份数据。
 */
@Singleton
class ChatMessageDisplayService internal constructor(
    private val dispatcher: PluginHookDispatcher,
    private val permissionRepository: PluginChatDisplayPermissionRepository,
    private val pluginManager: PluginManager,
    private val scope: CoroutineScope
) : ChatDisplayPort {
    @Inject
    constructor(
        dispatcher: PluginHookDispatcher,
        permissionRepository: PluginChatDisplayPermissionRepository,
        pluginManager: PluginManager
    ) : this(
        dispatcher = dispatcher,
        permissionRepository = permissionRepository,
        pluginManager = pluginManager,
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    )

    private val lock = Any()
    private val cache = object : LinkedHashMap<CacheKey, CacheEntry>(16, 0.75f, true) {}
    private val attempted = object : LinkedHashMap<CacheKey, Unit>(16, 0.75f, true) {}
    private val inFlight = HashMap<CacheKey, InFlightRequest>()
    private val pending = ArrayDeque<PendingRequest>()

    private val _displays = MutableStateFlow<Map<String, ChatDisplayText>>(emptyMap())

    /** 当前会话的 messageId → 显示投影；调用方必须先用 [ChatDisplayText.sourceText] 精确比对原文。 */
    override val displays: StateFlow<Map<String, ChatDisplayText>> = _displays.asStateFlow()

    private val _active = MutableStateFlow(false)

    /** 当前是否存在仍生效的授权目标；任一有效授权增删都会触发 [revision] 变化。 */
    override val active: StateFlow<Boolean> = _active.asStateFlow()

    private val _revision = MutableStateFlow(0L)

    /** 授权/插件/会话变化时递增；聊天列表据此重试当前可见消息。 */
    override val revision: StateFlow<Long> = _revision.asStateFlow()

    private var currentSessionId: String? = null
    private var lastActiveGrants: Map<String, PluginChatDisplayGrant> = emptyMap()
    private var cacheChars = 0
    private var generation = 0L

    init {
        scope.launch {
            combine(permissionRepository.grants, pluginManager.plugins) { grants, plugins ->
                val activePlugins = plugins
                    .filter { plugin -> plugin.isActive && plugin.declaresChatDisplayTransform() }
                    .associateBy { plugin -> plugin.id }
                grants.mapNotNull { (pluginId, grant) ->
                    val plugin = activePlugins[pluginId] ?: return@mapNotNull null
                    if (grant.matches(plugin)) pluginId to grant else null
                }.toMap()
            }.collect { activeGrants ->
                val jobs = synchronized(lock) {
                    val activeChanged = _active.value != activeGrants.isNotEmpty()
                    val grantsChanged = activeGrants != lastActiveGrants
                    if (!activeChanged && !grantsChanged) {
                        null
                    } else {
                        lastActiveGrants = activeGrants
                        _active.value = activeGrants.isNotEmpty()
                        invalidateLocked()
                    }
                }
                jobs?.forEach { it.cancel() }
            }
        }
    }

    /** 切换当前会话；不同会话会丢弃全部缓存、在途任务与界面投影。 */
    override fun setSession(sessionId: String?) {
        val jobs = synchronized(lock) {
            if (currentSessionId == sessionId) {
                null
            } else {
                currentSessionId = sessionId
                invalidateLocked()
            }
        }
        jobs?.forEach { it.cancel() }
    }

    /**
     * 请求一条已完成助手消息的显示投影。可重复调用：无有效授权时不触发插件调用；命中缓存、
     * 已有在途/排队调用或同一原文已失败时直接返回；并发已满时进入有界队列，队列也满则保持原文。
     */
    override fun request(sessionId: String?, messageId: String, text: String) {
        if (sessionId == null || messageId.isBlank() || text.isBlank()) return
        if (text.length > PluginHookTransform.MAX_CHAT_DISPLAY_CHARS) return
        val key = CacheKey(sessionId, messageId, text.hashCode(), text.length)
        val request = PendingRequest(
            sessionId = sessionId,
            messageId = messageId,
            text = text,
            key = key,
            token = Any()
        )
        var jobToStart: Job? = null
        synchronized(lock) {
            when {
                currentSessionId != sessionId || lastActiveGrants.isEmpty() -> Unit
                cacheLocked(key, text) != null -> publishDisplaysLocked()
                attempted.containsKey(key) -> Unit
                inFlight.containsKey(key) || pending.any { it.key == key } -> Unit
                else -> {
                    if (inFlight.size < MAX_IN_FLIGHT) {
                        attempted[key] = Unit
                        trimAttemptedLocked()
                        jobToStart = startLocked(request)
                    } else if (pending.size < MAX_PENDING) {
                        attempted[key] = Unit
                        trimAttemptedLocked()
                        pending.addLast(request)
                    }
                }
            }
        }
        jobToStart?.start()
    }

    /** 在锁内登记并返回一个尚未启动的 job；调用方在锁外 start。 */
    private fun startLocked(request: PendingRequest): Job {
        val job = scope.launch(start = CoroutineStart.LAZY) {
            transformAndStore(
                sessionId = request.sessionId,
                messageId = request.messageId,
                text = request.text,
                key = request.key,
                token = request.token
            )
        }
        inFlight[request.key] = InFlightRequest(
            token = request.token,
            job = job,
            generation = generation
        )
        job.invokeOnCompletion { onJobFinished(request.key, job) }
        return job
    }

    private fun onJobFinished(key: CacheKey, job: Job) {
        var next: Job? = null
        synchronized(lock) {
            if (inFlight[key]?.job === job) inFlight.remove(key)
            if (inFlight.size < MAX_IN_FLIGHT) {
                val queued = pending.removeFirstOrNull()
                if (queued != null) next = startLocked(queued)
            }
        }
        next?.start()
    }

    private suspend fun transformAndStore(
        sessionId: String,
        messageId: String,
        text: String,
        key: CacheKey,
        token: Any
    ) {
        val display = try {
            dispatcher.transformChatMessageDisplay(sessionId, messageId, text)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } ?: return
        synchronized(lock) {
            val inFlightRequest = inFlight[key] ?: return
            if (inFlightRequest.token !== token || inFlightRequest.generation != generation) return
            if (currentSessionId != sessionId) return
            putLocked(key, text, display)
            publishDisplaysLocked()
        }
    }

    /** 丢弃全部缓存、在途任务与界面投影；调用方必须已持有 [lock]。 */
    private fun invalidateLocked(): List<Job> {
        generation += 1
        val jobs = inFlight.values.map { it.job }
        inFlight.clear()
        pending.clear()
        cache.clear()
        attempted.clear()
        cacheChars = 0
        _displays.value = emptyMap()
        _revision.value = _revision.value + 1
        return jobs
    }

    private fun cacheLocked(key: CacheKey, text: String): String? {
        val entry = cache[key] ?: return null
        if (entry.sourceText != text) {
            cache.remove(key)
            cacheChars -= entry.chars
            publishDisplaysLocked()
            return null
        }
        return entry.displayText
    }

    private fun putLocked(key: CacheKey, sourceText: String, displayText: String) {
        val previous = cache.remove(key)
        if (previous != null) cacheChars -= previous.chars
        val entry = CacheEntry(sourceText, displayText)
        cache[key] = entry
        cacheChars += entry.chars
        while (cache.size > MAX_CACHE_ENTRIES || cacheChars > MAX_CACHE_CHARS) {
            val eldest = cache.entries.firstOrNull() ?: break
            cache.remove(eldest.key)
            cacheChars -= eldest.value.chars
        }
    }

    /** 由同一份有界缓存重建界面投影，缓存淘汰时对应投影自然消失。 */
    private fun publishDisplaysLocked() {
        val byMessage = LinkedHashMap<String, ChatDisplayText>(cache.size)
        for ((key, entry) in cache) {
            byMessage[key.messageId] = ChatDisplayText(
                sessionId = key.sessionId,
                sourceText = entry.sourceText,
                text = entry.displayText
            )
        }
        _displays.value = byMessage
    }

    private fun trimAttemptedLocked() {
        while (attempted.size > MAX_ATTEMPTED_ENTRIES) {
            val eldest = attempted.entries.firstOrNull() ?: break
            attempted.remove(eldest.key)
        }
    }

    private data class CacheKey(
        val sessionId: String,
        val messageId: String,
        val textHash: Int,
        val textLength: Int
    )

    private data class CacheEntry(
        val sourceText: String,
        val displayText: String
    ) {
        val chars: Int get() = sourceText.length + displayText.length
    }

    private data class InFlightRequest(
        val token: Any,
        val job: Job,
        val generation: Long
    )

    private data class PendingRequest(
        val sessionId: String,
        val messageId: String,
        val text: String,
        val key: CacheKey,
        val token: Any
    )

    private companion object {
        const val MAX_CACHE_ENTRIES = 128
        const val MAX_CACHE_CHARS = 256 * 1024
        const val MAX_IN_FLIGHT = 1
        const val MAX_PENDING = 16
        const val MAX_ATTEMPTED_ENTRIES = 128
    }
}