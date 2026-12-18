package com.aicode.feature.plugin.runtime

import com.aicode.feature.agent.domain.provider.ProviderInstanceFactory
import com.aicode.feature.agent.domain.tool.ToolRegistry
import com.aicode.feature.plugin.domain.PluginManager
import com.aicode.feature.settings.data.remote.ModelMetadataService
import com.aicode.feature.settings.data.repository.DefaultModelSettingsRepository
import com.aicode.feature.settings.data.repository.ExecutionModeHolder
import com.aicode.feature.settings.domain.repository.AIProviderRepository
import com.aicode.feature.workspace.data.repository.WorkspaceRepository
import com.aicode.feature.workspace.domain.FileAccessProvider
import com.aicode.feature.workspace.domain.PathHomeResolver
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * 插件模型句柄：把「供应商 + 模型 + 默认提示词/参数」封装成宿主托管的句柄，
 * 插件用它直接发起单次模型补全。不走聊天页 ViewModel，也不执行 Agent 工具循环。
 *
 * 请求可携带工具定义（宿主只透传给 provider、不执行）、assistant 工具调用与 tool 结果、
 * 各家的思考签名快照与图片；工具执行、跨轮上下文和 providerState 回传都由插件自己负责。
 *
 * 流式采用 start / read / cancel 的拉取式协议：请求体只经一次 JSON-RPC，
 * 事件在宿主缓冲后由插件按 cursor 批量读取，避免逐 token 跨进程调用。
 */
@Singleton
class PluginModelService internal constructor(
    private val pluginManager: PluginManager,
    private val providerRepository: AIProviderRepository,
    private val providerFactory: ProviderInstanceFactory,
    private val modelMetadataService: ModelMetadataService,
    private val defaultModelSettingsRepository: DefaultModelSettingsRepository,
    private val toolRegistry: ToolRegistry,
    private val fileAccess: FileAccessProvider,
    private val homeResolver: PathHomeResolver,
    private val workspaceRepository: WorkspaceRepository,
    private val executionModeHolder: ExecutionModeHolder,
    private val scope: CoroutineScope
) {
    @Inject
    constructor(
        pluginManager: PluginManager,
        providerRepository: AIProviderRepository,
        providerFactory: ProviderInstanceFactory,
        modelMetadataService: ModelMetadataService,
        defaultModelSettingsRepository: DefaultModelSettingsRepository,
        toolRegistry: ToolRegistry,
        fileAccess: FileAccessProvider,
        homeResolver: PathHomeResolver,
        workspaceRepository: WorkspaceRepository,
        executionModeHolder: ExecutionModeHolder
    ) : this(
        pluginManager = pluginManager,
        providerRepository = providerRepository,
        providerFactory = providerFactory,
        modelMetadataService = modelMetadataService,
        defaultModelSettingsRepository = defaultModelSettingsRepository,
        toolRegistry = toolRegistry,
        fileAccess = fileAccess,
        homeResolver = homeResolver,
        workspaceRepository = workspaceRepository,
        executionModeHolder = executionModeHolder,
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    )

    private val providers = PluginModelProviderGateway(
        providerRepository = providerRepository,
        providerFactory = providerFactory,
        modelMetadataService = modelMetadataService,
        defaultModelSettingsRepository = defaultModelSettingsRepository
    )
    private val registry = PluginModelRegistry(
        pluginManager = pluginManager,
        providers = providers
    )
    private val streams = PluginModelStreamEngine(
        registry = registry,
        providers = providers,
        toolRegistry = toolRegistry,
        fileAccess = fileAccess,
        homeResolver = homeResolver,
        workspaceRepository = workspaceRepository,
        executionModeHolder = executionModeHolder,
        scope = scope
    )

    init {
        scope.launch {
            while (isActive) {
                delay(CLEANUP_INTERVAL_MS)
                registry.cleanupStale()
            }
        }
    }

    /** 已配置的供应商；不返回 Key、地址、自定义头或代理配置。 */
    suspend fun listProviders(pluginId: String): JsonElement {
        registry.ensureAccess(pluginId)
        return providers.listProviders()
    }

    /** 供应商已添加的模型及元数据；默认不联网，不写回供应商配置。 */
    suspend fun listModels(pluginId: String, params: JsonObject): JsonElement {
        registry.ensureAccess(pluginId)
        return providers.listModels(params)
    }

    /** 创建句柄；provider/model 在每次请求时重新校验，用户改配置后下一次生效。 */
    suspend fun create(pluginId: String, params: JsonObject): JsonElement =
        registry.create(pluginId, params)

    fun close(pluginId: String, params: JsonObject): JsonElement =
        registry.close(pluginId, params)

    /** 发起一次流式补全；立即返回 streamId，事件由 [read] 拉取。 */
    suspend fun start(pluginId: String, params: JsonObject, origin: String): JsonElement =
        streams.start(pluginId, params, origin)

    /**
     * 按 cursor 读取一批事件；[waitMs] 内没有新事件时返回空批次。
     * done=true 时带 status 与 final/error。
     */
    suspend fun read(pluginId: String, params: JsonObject): JsonElement =
        streams.read(pluginId, params)

    fun cancel(pluginId: String, params: JsonObject): JsonElement =
        streams.cancel(pluginId, params)

    /** 页面关闭时取消该页面发起的流，不影响同插件的 runtime 请求。 */
    fun closeOrigin(origin: String) {
        streams.closeOrigin(origin)
    }

    /** 插件停用、卸载或版本替换时调用：关闭全部句柄并取消在途流。 */
    fun closePlugin(pluginId: String) {
        registry.closePlugin(pluginId)
    }

    private companion object {
        const val CLEANUP_INTERVAL_MS = 60_000L
    }
}
