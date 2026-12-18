package com.aicode.feature.plugin.runtime

import com.aicode.core.util.FileLogger
import com.aicode.feature.plugin.domain.InstalledPlugin
import com.aicode.feature.plugin.domain.PluginHook
import com.aicode.feature.plugin.domain.PluginHookEvents
import com.aicode.feature.plugin.domain.PluginHookModes
import com.aicode.feature.plugin.domain.PluginManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.util.concurrent.ConcurrentHashMap

/** 单个 hook 的熔断状态；[openUntilMs] 为 0 表示电路关闭。 */
data class HookHealth(
    val consecutiveFailures: Int = 0,
    val openUntilMs: Long = 0L,
    val lastError: String? = null
) {
    fun isOpen(nowMs: Long = System.currentTimeMillis()): Boolean = openUntilMs > nowMs
}

/**
 * 通用 hook 派发引擎：维护事件/模式索引、并发额度、熔断状态与运行时 JSON-RPC 调用。
 * 只负责把 payload 送给生效 hook，不解释返回值；变换与审核语义见 [HookTransformHandlers]。
 */
internal class HookDispatchEngine(
    private val pluginManager: PluginManager,
    private val runtime: PluginRuntimeManager
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 热路径共享的 hook 并发额度：观察型事件再多，同时执行的运行时 RPC 也不超过这个数。 */
    private val invokeSlots = Semaphore(MAX_CONCURRENT_HOOKS)
    // 用户回到前台的通知需要在代审核仍等待决定时送达。
    private val foregroundSlots = Semaphore(1)

    @Volatile
    private var hookSnapshot: HookSnapshot? = null

    private val circuits = ConcurrentHashMap<String, CircuitState>()

    private val _hookHealth = MutableStateFlow<Map<String, HookHealth>>(emptyMap())

    /** 各 hook 的连续失败与熔断状态；`agent.permission.review` 的 allow/deny 不计入失败。 */
    val hookHealth: StateFlow<Map<String, HookHealth>> = _hookHealth.asStateFlow()

    /**
     * 按 [PluginManager.plugins] 的列表实例身份缓存 hook 索引，插件集合不变时不再重扫。
     * 列表每次发布都是新实例，因此身份变化即代表需要重建。
     */
    private fun snapshot(): HookSnapshot {
        pluginManager.ensureLoaded()
        val plugins = pluginManager.plugins.value
        val cached = hookSnapshot
        if (cached != null && cached.plugins === plugins) return cached
        return buildSnapshot(plugins).also { hookSnapshot = it }
    }

    private fun buildSnapshot(plugins: List<InstalledPlugin>): HookSnapshot {
        val byEventMode = HashMap<EventMode, MutableList<Pair<String, PluginHook>>>()
        val activeKeys = HashSet<HookKey>()
        plugins.filter { it.isActive }.forEach { plugin ->
            plugin.content.hooks.forEach { hook ->
                activeKeys += HookKey(hook.key, hook.mode)
                byEventMode.getOrPut(EventMode(hook.event, hook.mode)) { mutableListOf() }
                    .add(plugin.record.version to hook)
            }
        }
        return HookSnapshot(
            plugins = plugins,
            byEventMode = byEventMode.mapValues { (_, hooks) -> hooks.toList() },
            activeKeys = activeKeys
        )
    }

    private data class EventMode(val event: String, val mode: String)

    private data class HookKey(val key: String, val mode: String)

    private class HookSnapshot(
        val plugins: List<InstalledPlugin>,
        val byEventMode: Map<EventMode, List<Pair<String, PluginHook>>>,
        val activeKeys: Set<HookKey>
    )

    /** 是否存在指定事件与模式的 hook；索引随 [PluginManager.plugins] 的列表实例更新。 */
    fun hasHooks(event: String, mode: String): Boolean = try {
        snapshot().byEventMode[EventMode(event, mode)]?.isNotEmpty() == true
    } catch (e: Exception) {
        FileLogger.w(TAG, "读取插件失败: ${e.javaClass.simpleName}")
        false
    }

    suspend fun hooksFor(event: String, mode: String): List<Pair<String, PluginHook>> =
        withContext(Dispatchers.IO) {
            try {
                snapshot().byEventMode[EventMode(event, mode)].orEmpty()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                FileLogger.w(TAG, "hook 调度失败: $event (${e.javaClass.simpleName})")
                emptyList()
            }
        }

    fun isActiveHook(hook: PluginHook, mode: String): Boolean = try {
        snapshot().activeKeys.contains(HookKey(hook.key, mode))
    } catch (e: Exception) {
        FileLogger.w(TAG, "hook 状态读取失败: ${hook.pluginId}/${hook.localId} (${e.javaClass.simpleName})")
        false
    }

    /**
     * 受并发额度与熔断保护地调用一次 hook。调用失败向上抛出，由调用方按各自语义兜底；
     * 熔断打开或等待并发额度超时时返回 null，这两种情况都不算 hook 调用失败。
     */
    suspend fun performHookCall(
        hook: PluginHook,
        version: String,
        payload: JsonObject,
        timeoutMs: Long,
        canInvoke: (() -> Boolean)? = null
    ): JsonElement? {
        if (timeoutMs <= 0L || canInvoke?.invoke() == false) return null
        if (!allowHookCall(hook)) {
            FileLogger.d(TAG, "hook 熔断中，跳过: ${hook.pluginId}/${hook.localId}")
            return null
        }
        val slots = if (hook.event == PluginHookEvents.APP_FOREGROUND_CHANGED) foregroundSlots else invokeSlots
        var remaining = timeoutMs
        if (!slots.tryAcquire()) {
            val deadline = System.currentTimeMillis() + timeoutMs
            val acquired = try {
                withTimeoutOrNull(timeoutMs) {
                    slots.acquire()
                    true
                } ?: false
            } catch (e: CancellationException) {
                releaseProbe(hook)
                throw e
            }
            if (!acquired) {
                releaseProbe(hook)
                FileLogger.w(TAG, "hook 并发额度已满，跳过: ${hook.pluginId}/${hook.localId}")
                return null
            }
            remaining = deadline - System.currentTimeMillis()
        }
        try {
            if (remaining <= 0L || canInvoke?.invoke() == false) {
                releaseProbe(hook)
                return null
            }
            val result = runtime.invoke(
                pluginId = hook.pluginId,
                version = version,
                runtime = hook.runtime,
                handler = hook.handler,
                args = payload,
                method = "hook.invoke",
                timeoutMs = remaining
            )
            recordHookSuccess(hook)
            return result
        } catch (e: CancellationException) {
            releaseProbe(hook)
            throw e
        } catch (e: Exception) {
            recordHookFailure(hook, e)
            throw e
        } finally {
            slots.release()
        }
    }

    /**
     * hook 可以通过返回 `{ logs: ["..."] }` 把调试信息写进宿主日志。
     * 行数与单条长度都有上限，避免插件日志刷屏。
     */
    fun writeHookLogs(hook: PluginHook, result: JsonElement) {
        val logs = (result as? JsonObject)?.get("logs") as? JsonArray ?: return
        logs.take(MAX_LOG_LINES).forEach { item ->
            val text = (item as? JsonPrimitive)?.contentOrNull?.take(MAX_LOG_CHARS) ?: return@forEach
            FileLogger.i(TAG, "[${hook.pluginId}/${hook.localId}] $text")
        }
    }

    /** 异步派发 observe hook；执行前再确认 hook 仍生效，失败只记日志。 */
    fun dispatchObserve(event: String, payload: JsonObject, canInvoke: (() -> Boolean)? = null) {
        scope.launch {
            val targets = hooksFor(event, PluginHookModes.OBSERVE)
            if (targets.isEmpty()) return@launch
            coroutineScope {
                targets.map { (version, hook) ->
                    async { invoke(version, hook, payload, canInvoke = canInvoke) }
                }.awaitAll()
            }
        }
    }

    private suspend fun invoke(
        version: String,
        hook: PluginHook,
        payload: JsonObject,
        timeoutMs: Long = HOOK_TIMEOUT_MS,
        canInvoke: (() -> Boolean)? = null
    ) {
        // 派发是异步的：执行前再确认 hook 仍生效且未撤权，避免停用后旧任务继续跑。
        if (!isActiveHook(hook, PluginHookModes.OBSERVE)) return
        try {
            val result = performHookCall(hook, version, payload, timeoutMs, canInvoke) ?: return
            writeHookLogs(hook, result)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FileLogger.w(TAG, "插件生命周期 hook 调用失败: ${hook.pluginId}/${hook.event} (${e.javaClass.simpleName})")
        }
    }

    /** 只向指定插件自己的 observe hook 异步派发；插件不存在时什么都不做。 */
    fun dispatchPluginEvent(event: String, pluginId: String, payload: (InstalledPlugin) -> JsonObject) {
        scope.launch {
            val plugin = findPlugin(pluginId) ?: return@launch
            dispatchToPlugin(event = event, plugin = plugin, payload = payload(plugin))
        }
    }

    /** 只向指定插件自己的 observe hook 派发并等待；插件不存在时什么都不做。 */
    suspend fun dispatchPluginEventAndAwait(
        event: String,
        pluginId: String,
        payload: (InstalledPlugin) -> JsonObject
    ) {
        val plugin = findPlugin(pluginId) ?: return
        dispatchToPluginAndAwait(event = event, plugin = plugin, payload = payload(plugin))
    }

    private fun dispatchToPlugin(event: String, plugin: InstalledPlugin, payload: JsonObject) {
        val hooks = lifecycleHooks(plugin, event)
        if (hooks.isEmpty()) return
        scope.launch {
            coroutineScope {
                hooks.map { hook ->
                    async { invoke(plugin.record.version, hook, payload) }
                }.awaitAll()
            }
        }
    }

    private suspend fun dispatchToPluginAndAwait(
        event: String,
        plugin: InstalledPlugin,
        payload: JsonObject
    ) {
        val hooks = lifecycleHooks(plugin, event)
        if (hooks.isEmpty()) return
        val completed = withTimeoutOrNull(LIFECYCLE_TOTAL_TIMEOUT_MS) {
            coroutineScope {
                hooks.map { hook ->
                    async {
                        invoke(plugin.record.version, hook, payload, LIFECYCLE_HOOK_TIMEOUT_MS)
                    }
                }.awaitAll()
            }
            true
        }
        if (completed == null) {
            FileLogger.w(TAG, "插件生命周期 hook 等待超时: ${plugin.id}/$event")
        }
    }

    private fun lifecycleHooks(plugin: InstalledPlugin, event: String): List<PluginHook> =
        plugin.content.hooks.filter { it.event == event && it.mode == PluginHookModes.OBSERVE }

    suspend fun findPlugin(pluginId: String): InstalledPlugin? = withContext(Dispatchers.IO) {
        try {
            pluginManager.ensureLoaded()
            pluginManager.plugins.value.firstOrNull { it.id == pluginId }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FileLogger.w(TAG, "读取插件失败: $pluginId (${e.javaClass.simpleName})")
            null
        }
    }

    fun payload(
        runId: String,
        sessionId: String,
        mode: String,
        scope: String,
        agentName: String?,
        extra: JsonObjectBuilder.() -> Unit
    ): JsonObject = buildJsonObject {
        put("runId", runId)
        put("sessionId", sessionId)
        put("mode", mode)
        put("scope", scope)
        put("agentName", if (agentName == null) JsonNull else JsonPrimitive(agentName))
        extra()
    }

    private fun allowHookCall(hook: PluginHook): Boolean {
        val state = circuitFor(hook)
        return synchronized(state) {
            val now = System.currentTimeMillis()
            when {
                state.openUntilMs == 0L -> true
                now < state.openUntilMs -> false
                state.probeInFlight -> false
                else -> {
                    state.probeInFlight = true
                    true
                }
            }
        }
    }

    private fun recordHookSuccess(hook: PluginHook) {
        val state = circuitFor(hook)
        var recovered = false
        var changed = false
        synchronized(state) {
            recovered = state.openUntilMs != 0L
            changed = recovered || state.consecutiveFailures > 0 || state.lastError != null
            state.consecutiveFailures = 0
            state.openUntilMs = 0L
            state.lastError = null
            state.probeInFlight = false
        }
        if (changed) publishHealth()
        if (recovered) {
            FileLogger.i(TAG, "hook 熔断恢复: ${hook.pluginId}/${hook.localId}")
        }
    }

    private fun recordHookFailure(hook: PluginHook, error: Exception) {
        val state = circuitFor(hook)
        val category = errorCategory(error)
        var failures = 0
        var opened = false
        synchronized(state) {
            state.probeInFlight = false
            state.consecutiveFailures += 1
            state.lastError = category
            failures = state.consecutiveFailures
            if (failures >= FAILURE_THRESHOLD) {
                state.openUntilMs = System.currentTimeMillis() + OPEN_DURATION_MS
                opened = true
            }
        }
        publishHealth()
        if (opened) {
            FileLogger.w(
                TAG,
                "hook 熔断打开 ${OPEN_DURATION_MS / 1000}s: ${hook.pluginId}/${hook.localId} " +
                    "连续失败 $failures 次，最近错误 $category"
            )
        }
    }

    private fun releaseProbe(hook: PluginHook) {
        val state = circuits[healthKey(hook)] ?: return
        synchronized(state) { state.probeInFlight = false }
    }

    private fun circuitFor(hook: PluginHook): CircuitState =
        circuits.computeIfAbsent(healthKey(hook)) { CircuitState() }

    private fun healthKey(hook: PluginHook): String = "${hook.pluginId}/${hook.localId}"

    private fun publishHealth() {
        _hookHealth.value = circuits.mapValues { (_, state) ->
            synchronized(state) {
                HookHealth(
                    consecutiveFailures = state.consecutiveFailures,
                    openUntilMs = state.openUntilMs,
                    lastError = state.lastError
                )
            }
        }
    }

    private fun errorCategory(error: Exception): String = when {
        error is PluginProcessException && error.code == "PLUGIN_TIMEOUT" -> "timeout"
        error is PluginProcessException -> error.code
        else -> error.javaClass.simpleName
    }

    private class CircuitState {
        var consecutiveFailures = 0
        var openUntilMs = 0L
        var lastError: String? = null
        var probeInFlight = false
    }

    private companion object {
        const val TAG = "PluginHook"
        const val HOOK_TIMEOUT_MS = 30_000L

        /** 同时执行的 hook 运行时 RPC 上限，避免观察型事件把插件进程打满。 */
        const val MAX_CONCURRENT_HOOKS = 8
        const val FAILURE_THRESHOLD = 3
        const val OPEN_DURATION_MS = 60_000L

        /** 停用/卸载前的清理最多等 10 秒，插件不能借此阻止操作。 */
        const val LIFECYCLE_HOOK_TIMEOUT_MS = 10_000L
        const val LIFECYCLE_TOTAL_TIMEOUT_MS = 10_000L
        const val MAX_LOG_LINES = 50
        const val MAX_LOG_CHARS = 500
    }
}
