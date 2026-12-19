package com.aicode.feature.plugin.runtime

import com.aicode.feature.plugin.domain.InstalledPlugin
import com.aicode.feature.plugin.domain.PluginHostException
import com.aicode.feature.plugin.domain.PluginHostPaths
import com.aicode.feature.plugin.domain.PluginManager
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Job
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import com.aicode.feature.agent.domain.provider.PluginProviderIds

/** 插件安装版本快照：版本变化后旧句柄与流全部失效。 */
internal data class InstallRevision(
    val version: String,
    val installRevision: String?,
    val installedAt: Long,
    val archiveSha256: String
)

/** 一个插件创建的模型句柄。 */
internal class Handle(
    val id: String,
    val pluginId: String,
    val pluginRevision: InstallRevision,
    val providerId: String,
    val model: String,
    val name: String?,
    val systemPrompt: String?,
    val params: ModelParams,
    val createdAt: Long
)

/**
 * 模型句柄与在途流的注册表：集中持有生命周期锁、句柄表、流表和插件关闭修订号，
 * 句柄关闭与流取消在这里原子地完成。
 */
internal class PluginModelRegistry(
    private val pluginManager: PluginManager,
    private val providers: PluginModelProviderGateway
) {
    private val lifecycleLock = Any()
    private val pluginCloseRevisions = mutableMapOf<String, Long>()
    private val handles = ConcurrentHashMap<String, Handle>()
    private val streams = ConcurrentHashMap<String, Stream>()

    /** 创建句柄；provider/model 在每次请求时重新校验，用户改配置后下一次生效。 */
    suspend fun create(pluginId: String, params: JsonObject): JsonElement {
        val (plugin, closeRevision) = synchronized(lifecycleLock) {
            ensureAccess(pluginId) to (pluginCloseRevisions[pluginId] ?: 0L)
        }
        val providerId = PluginHostPaths.requireString(params, "providerId").trim()
        if (providerId.isEmpty()) throw paramInvalid("providerId is blank")
        if (PluginProviderIds.pluginIdOf(providerId) == pluginId) {
            throw PluginHostException(
                "SELF_PROVIDER_FORBIDDEN",
                "a plugin cannot create a model handle for its own provider"
            )
        }
        val config = providers.requireProvider(providerId)
        providers.ensureProviderUsable(config)
        val model = providers.resolveModel(config, optionalString(params, "model"))
        val metadata = providers.resolveMetadata(config, model)
        providers.ensureChatModel(metadata)
        val systemPrompt = optionalString(params, "systemPrompt")?.also {
            if (it.length > MAX_SYSTEM_PROMPT_CHARS) throw paramInvalid("systemPrompt too long")
        }
        val modelParams = providers.parseParams(params["params"])
        providers.validateParams(modelParams, metadata)
        val name = optionalString(params, "name")?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.also { if (it.length > MAX_HANDLE_NAME_CHARS) throw paramInvalid("name too long") }
        val handle = Handle(
            id = UUID.randomUUID().toString(),
            pluginId = pluginId,
            pluginRevision = plugin.installRevision(),
            providerId = config.id,
            model = model,
            name = name,
            systemPrompt = systemPrompt,
            params = modelParams,
            createdAt = System.currentTimeMillis()
        )
        synchronized(lifecycleLock) {
            val currentPlugin = ensureAccess(pluginId)
            if (currentPlugin.installRevision() != handle.pluginRevision ||
                (pluginCloseRevisions[pluginId] ?: 0L) != closeRevision
            ) {
                throw PluginHostException("PLUGIN_INACTIVE", "plugin model access was closed or replaced")
            }
            enforceHandleLimit(pluginId)
            handles[handle.id] = handle
        }
        return buildJsonObject { put("handle", handleJson(handle)) }
    }

    fun close(pluginId: String, params: JsonObject): JsonElement {
        ensureAccess(pluginId)
        val handleId = PluginHostPaths.requireString(params, "handleId").trim()
        val handle = handles[handleId]?.takeIf { it.pluginId == pluginId }
            ?: throw PluginHostException("HANDLE_NOT_FOUND", "model handle not found: $handleId")
        closeHandle(handle)
        return buildJsonObject { put("ok", true) }
    }

    /** 插件停用、卸载或版本替换时调用：关闭全部句柄并取消在途流。 */
    fun closePlugin(pluginId: String) {
        val closing = synchronized(lifecycleLock) {
            pluginCloseRevisions[pluginId] = (pluginCloseRevisions[pluginId] ?: 0L) + 1L
            handles.values.filter { it.pluginId == pluginId }
                .forEach { handles.remove(it.id, it) }
            streams.values.filter { it.pluginId == pluginId }
        }
        closing.forEach(::cancelStream)
    }

    fun handle(handleId: String, pluginId: String): Handle? =
        handles[handleId]?.takeIf { it.pluginId == pluginId }

    fun stream(streamId: String, pluginId: String): Stream? =
        streams[streamId]?.takeIf { it.pluginId == pluginId }

    fun streamsByOrigin(origin: String): List<Stream> =
        streams.values.filter { it.origin == origin }

    /** 在生命周期锁内完成访问校验、限额检查、任务绑定与流发布。 */
    fun publishStream(
        pluginId: String,
        handle: Handle,
        origin: String,
        startJob: (Stream) -> Job
    ): Stream {
        val stream = Stream(
            id = UUID.randomUUID().toString(),
            pluginId = pluginId,
            origin = origin,
            handleId = handle.id
        )
        synchronized(lifecycleLock) {
            ensureAccess(pluginId)
            if (handles[handle.id] !== handle) {
                throw PluginHostException("HANDLE_NOT_FOUND", "model handle not found: ${handle.id}")
            }
            enforceStreamLimit(pluginId)
            // 先绑定可取消的惰性任务再发布流，关闭操作不会漏掉尚未赋值的 job。
            val job = startJob(stream)
            stream.job = job
            streams[stream.id] = stream
            job.start()
        }
        return stream
    }

    fun cleanupStale() {
        val now = System.currentTimeMillis()
        streams.values.filter { it.done && now - it.doneAt > DONE_TTL_MS }
            .forEach { streams.remove(it.id, it) }
        streams.values.filter { !it.done && now - it.lastReadAt > STREAM_IDLE_MS }
            .forEach { cancelStream(it) }
    }

    fun ensureAccess(pluginId: String): InstalledPlugin {
        pluginManager.ensureLoaded()
        val plugin = pluginManager.plugins.value.firstOrNull { it.id == pluginId && it.isActive }
            ?: throw PluginHostException("PLUGIN_INACTIVE", "plugin is not active: $pluginId")
        if (plugin.content.modelAccess == null) {
            throw PluginHostException(
                "MODEL_ACCESS_NOT_DECLARED",
                "plugin did not declare contributes.modelAccess"
            )
        }
        val revision = plugin.installRevision()
        handles.values
            .filter { it.pluginId == pluginId && it.pluginRevision != revision }
            .forEach(::closeHandle)
        return plugin
    }

    private fun InstalledPlugin.installRevision(): InstallRevision = InstallRevision(
        version = record.version,
        installRevision = record.installRevision,
        installedAt = record.installedAt,
        archiveSha256 = record.archiveSha256
    )

    private fun closeHandle(handle: Handle) {
        val closing = synchronized(lifecycleLock) {
            handles.remove(handle.id, handle)
            streams.values.filter { it.handleId == handle.id }
        }
        closing.forEach(::cancelStream)
    }

    private fun enforceHandleLimit(pluginId: String) {
        cleanupStale()
        if (handles.values.count { it.pluginId == pluginId } >= MAX_HANDLES_PER_PLUGIN) {
            throw PluginHostException("HANDLE_LIMIT", "too many model handles for this plugin")
        }
        if (handles.size >= MAX_HANDLES_TOTAL) {
            throw PluginHostException("HANDLE_LIMIT", "too many model handles")
        }
    }

    private fun enforceStreamLimit(pluginId: String) {
        val active = streams.values.count { !it.done }
        if (streams.values.count { !it.done && it.pluginId == pluginId } >= MAX_STREAMS_PER_PLUGIN) {
            throw PluginHostException("STREAM_LIMIT", "too many active model streams for this plugin")
        }
        if (active >= MAX_STREAMS_TOTAL) {
            throw PluginHostException("STREAM_LIMIT", "too many active model streams")
        }
    }

    private fun handleJson(handle: Handle): JsonObject = buildJsonObject {
        put("id", handle.id)
        put("providerId", handle.providerId)
        put("model", handle.model)
        handle.name?.let { put("name", it) }
        put("params", paramsJson(handle.params))
        put("createdAt", handle.createdAt)
    }

    private fun paramsJson(params: ModelParams): JsonObject = buildJsonObject {
        params.reasoningEffort?.let { put("reasoningEffort", it) }
        params.maxOutputTokens?.let { put("maxOutputTokens", it) }
        params.temperature?.let { put("temperature", it) }
    }

    private fun optionalString(params: JsonObject, key: String): String? {
        val raw = params[key] ?: return null
        if (raw is JsonNull) return null
        return (raw as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw paramInvalid("$key must be a string")
    }

    private fun paramInvalid(message: String): PluginHostException =
        PluginHostException("PARAM_INVALID", message)

    internal companion object {
        const val MAX_SYSTEM_PROMPT_CHARS = 64 * 1024
        const val MAX_HANDLE_NAME_CHARS = 64
        const val MAX_HANDLES_PER_PLUGIN = 16
        const val MAX_HANDLES_TOTAL = 128
        const val MAX_STREAMS_PER_PLUGIN = 8
        const val MAX_STREAMS_TOTAL = 32
        const val STREAM_IDLE_MS = 5 * 60_000L
        const val DONE_TTL_MS = 5 * 60_000L
    }
}
