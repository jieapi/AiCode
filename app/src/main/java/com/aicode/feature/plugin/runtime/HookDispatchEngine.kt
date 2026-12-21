package com.aicode.feature.plugin.runtime

import com.aicode.core.util.FileLogger
import com.aicode.feature.plugin.domain.HookEventSpec
import com.aicode.feature.plugin.domain.InstalledPlugin
import com.aicode.feature.plugin.domain.PluginHook
import com.aicode.feature.plugin.domain.PluginHookModes
import com.aicode.feature.plugin.domain.PluginManager
import com.aicode.feature.plugin.domain.PluginObserveEvent
import com.aicode.feature.plugin.domain.PluginRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.util.concurrent.ConcurrentHashMap

/** hook 事件 payload 的序列化配置：`event` 判别键即事件名，可空字段显式输出 null，默认值也输出，与历史 payload 一致。 */
internal val HOOK_JSON = Json {
    classDiscriminator = "event"
    encodeDefaults = true
    explicitNulls = true
}

/** 把只读事件序列化成发给插件 / 页面的 payload；`event` 判别键即事件名。 */
internal fun PluginObserveEvent.toJsonObject(): JsonObject =
    HOOK_JSON.encodeToJsonElement(PluginObserveEvent.serializer(), this).jsonObject

/** 派发引擎调用插件运行时所需的最小接口，由 [PluginRuntimeManager] 实现，测试可替换。 */
interface HookRuntimeInvoker {
    suspend fun invoke(
        pluginId: String,
        version: String,
        runtime: PluginRuntime,
        handler: String,
        args: JsonObject,
        method: String = "hook.invoke",
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): JsonElement

    companion object {
        /** 与 PluginRuntimeManager 的工具调用默认超时一致，保持省略 timeoutMs 的既有调用方行为不变。 */
        const val DEFAULT_TIMEOUT_MS = 120_000L
    }
}

/**
 * 通用 hook 派发引擎：维护事件/模式索引、并发额度、熔断状态与运行时 JSON-RPC 调用。
 * 只负责把 payload 送给生效 hook，不解释返回值；变换与审核语义见 [HookTransformHandlers]。
 */
internal class HookDispatchEngine(
    private val pluginManager: PluginManager,
    private val runtime: HookRuntimeInvoker,
    private val nowMs: () -> Long = { System.currentTimeMillis() }
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 热路径共享的 hook 并发额度：观察型事件再多，同时执行的运行时 RPC 也不超过这个数。 */
    private val invokeSlots = Semaphore(MAX_CONCURRENT_HOOKS)
    // 用户回到前台的通知需要在代审核仍等待决定时送达。
    private val foregroundSlots = Semaphore(1)

    @Volatile
    private var hookSnapshot: HookSnapshot? = null

    private val circuits = ConcurrentHashMap<String, CircuitState>()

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

    /** 是否存在声明该事件的 hook；索引随 [PluginManager.plugins] 的列表实例更新。 */
    fun hasHooks(spec: HookEventSpec): Boolean = try {
        snapshot().byEventMode[EventMode(spec.event, spec.mode)]?.isNotEmpty() == true
    } catch (e: Exception) {
        FileLogger.w(TAG, "读取插件失败: ${e.javaClass.simpleName}")
        false
    }

    /** 声明了该事件且模式匹配的生效 hook，按插件安装顺序；调用期间插件被停用时由 [isActiveHook] 再筛一次。 */
    suspend fun hooksFor(spec: HookEventSpec): List<Pair<String, PluginHook>> =
        withContext(Dispatchers.IO) {
            try {
                snapshot().byEventMode[EventMode(spec.event, spec.mode)].orEmpty()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                FileLogger.w(TAG, "hook 调度失败: ${spec.event} (${e.javaClass.simpleName})")
                emptyList()
            }
        }

    fun isActiveHook(hook: PluginHook, spec: HookEventSpec): Boolean = try {
        snapshot().activeKeys.contains(HookKey(hook.key, spec.mode))
    } catch (e: Exception) {
        PluginLog.w(hook.pluginId, "hook 状态读取失败: ${hook.localId} (${e.javaClass.simpleName})")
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
            PluginLog.d(hook.pluginId, "hook 熔断中，跳过: ${hook.localId}")
            return null
        }
        val slots = if (hook.event == HookEventSpec.APP_FOREGROUND_CHANGED.event) foregroundSlots else invokeSlots
        // observe 没有总预算兜底，排队太久的事件不如丢弃：额度满时最多等 OBSERVE_SLOT_WAIT_MS；
        // transform / review 有各自的总预算，仍按 timeoutMs 排队。
        val observe = hook.mode == PluginHookModes.OBSERVE
        val slotWaitMs = if (observe) minOf(OBSERVE_SLOT_WAIT_MS, timeoutMs) else timeoutMs
        var remaining = timeoutMs
        if (!slots.tryAcquire()) {
            val deadline = nowMs() + timeoutMs
            val acquired = try {
                withTimeoutOrNull(slotWaitMs) {
                    slots.acquire()
                    true
                } ?: false
            } catch (e: CancellationException) {
                releaseProbe(hook)
                throw e
            }
            if (!acquired) {
                releaseProbe(hook)
                val message = "hook 并发额度已满，跳过: ${hook.localId}"
                if (observe) PluginLog.d(hook.pluginId, message) else PluginLog.w(hook.pluginId, message)
                return null
            }
            remaining = deadline - nowMs()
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
            PluginLog.i(hook.pluginId, "[${hook.localId}] $text")
        }
    }

    /** 异步派发 observe hook；执行前再确认 hook 仍生效，失败只记日志。 */
    fun dispatchObserve(spec: HookEventSpec, payload: JsonObject, canInvoke: (() -> Boolean)? = null) {
        scope.launch {
            val targets = hooksFor(spec)
            if (targets.isEmpty()) return@launch
            coroutineScope {
                targets.map { (version, hook) ->
                    async { invoke(spec, version, hook, payload, canInvoke = canInvoke) }
                }.awaitAll()
            }
        }
    }

    private suspend fun invoke(
        spec: HookEventSpec,
        version: String,
        hook: PluginHook,
        payload: JsonObject,
        timeoutMs: Long = HOOK_TIMEOUT_MS,
        canInvoke: (() -> Boolean)? = null
    ) {
        // 派发是异步的：执行前再确认 hook 仍生效且未撤权，避免停用后旧任务继续跑。
        if (!isActiveHook(hook, spec)) return
        try {
            val result = performHookCall(hook, version, payload, timeoutMs, canInvoke) ?: return
            writeHookLogs(hook, result)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            PluginLog.w(
                hook.pluginId,
                "插件生命周期 hook 调用失败: ${hook.event} (${errorCategory(e)})${e.message?.let { " $it" } ?: ""}"
            )
        }
    }

    /** 只向指定插件自己的 observe hook 异步派发；插件不存在时什么都不做。 */
    fun dispatchPluginEvent(
        spec: HookEventSpec,
        pluginId: String,
        event: (InstalledPlugin) -> PluginObserveEvent
    ) {
        scope.launch {
            val plugin = findPlugin(pluginId) ?: return@launch
            dispatchToPlugin(spec, plugin, event(plugin))
        }
    }

    /** 只向指定插件自己的 observe hook 派发并等待；插件不存在时什么都不做。 */
    suspend fun dispatchPluginEventAndAwait(
        spec: HookEventSpec,
        pluginId: String,
        event: (InstalledPlugin) -> PluginObserveEvent
    ) {
        val plugin = findPlugin(pluginId) ?: return
        dispatchToPluginAndAwait(spec, plugin, event(plugin))
    }

    private fun dispatchToPlugin(spec: HookEventSpec, plugin: InstalledPlugin, event: PluginObserveEvent) {
        val hooks = lifecycleHooks(plugin, spec)
        if (hooks.isEmpty()) return
        val payload = event.toJsonObject()
        scope.launch {
            coroutineScope {
                hooks.map { hook ->
                    async { invoke(spec, plugin.record.version, hook, payload) }
                }.awaitAll()
            }
        }
    }

    private suspend fun dispatchToPluginAndAwait(spec: HookEventSpec, plugin: InstalledPlugin, event: PluginObserveEvent) {
        val hooks = lifecycleHooks(plugin, spec)
        if (hooks.isEmpty()) return
        val payload = event.toJsonObject()
        val completed = withTimeoutOrNull(LIFECYCLE_TOTAL_TIMEOUT_MS) {
            coroutineScope {
                hooks.map { hook ->
                    async {
                        invoke(spec, plugin.record.version, hook, payload, LIFECYCLE_HOOK_TIMEOUT_MS)
                    }
                }.awaitAll()
            }
            true
        }
        if (completed == null) {
            PluginLog.w(plugin.id, "插件生命周期 hook 等待超时: ${spec.event}")
        }
    }

    private fun lifecycleHooks(plugin: InstalledPlugin, spec: HookEventSpec): List<PluginHook> =
        plugin.content.hooks.filter { it.event == spec.event && it.mode == spec.mode }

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

    /** 可写 hook 的 payload：`event` 判别键与 observe 事件一致，便于插件按同一结构路由。 */
    fun payload(
        spec: HookEventSpec,
        runId: String,
        sessionId: String,
        mode: String,
        scope: String,
        agentName: String?,
        extra: JsonObjectBuilder.() -> Unit
    ): JsonObject = buildJsonObject {
        put("event", spec.event)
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
            val now = nowMs()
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
        synchronized(state) {
            recovered = state.openUntilMs != 0L
            state.consecutiveFailures = 0
            state.openUntilMs = 0L
            state.lastError = null
            state.probeInFlight = false
        }
        if (recovered) {
            PluginLog.i(hook.pluginId, "hook 熔断恢复: ${hook.localId}")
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
                state.openUntilMs = nowMs() + OPEN_DURATION_MS
                opened = true
            }
        }
        if (opened) {
            PluginLog.w(
                hook.pluginId,
                "hook 熔断打开 ${OPEN_DURATION_MS / 1000}s: ${hook.localId} " +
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

        /** observe hook 等待并发额度的上限；transform / review 不受此限，按各自的总预算排队。 */
        const val OBSERVE_SLOT_WAIT_MS = 1_000L
        const val FAILURE_THRESHOLD = 3
        const val OPEN_DURATION_MS = 60_000L

        /** 停用/卸载前的清理最多等 10 秒，插件不能借此阻止操作。 */
        const val LIFECYCLE_HOOK_TIMEOUT_MS = 10_000L
        const val LIFECYCLE_TOTAL_TIMEOUT_MS = 10_000L
        const val MAX_LOG_LINES = 50
        const val MAX_LOG_CHARS = 500
    }
}
