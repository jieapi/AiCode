package com.aicode.feature.plugin.runtime

import com.aicode.feature.plugin.domain.PluginHostException
import com.aicode.feature.plugin.domain.PluginHostPaths
import com.aicode.feature.plugin.domain.PluginManager
import com.aicode.feature.plugin.domain.PluginProviderFormats
import com.aicode.feature.settings.data.local.CustomModelMetadataStore
import com.aicode.feature.settings.data.remote.ModelMetadataService
import com.aicode.feature.settings.data.repository.CompactionModelSettingsRepository
import com.aicode.feature.settings.data.repository.DefaultModelSettingsRepository
import com.aicode.feature.settings.data.repository.ImageGenModelSettingsRepository
import com.aicode.feature.settings.data.repository.SubagentTierSettingsRepository
import com.aicode.feature.settings.data.repository.TitleModelSettingsRepository
import com.aicode.feature.settings.data.repository.VisionModelSettingsRepository
import com.aicode.feature.agent.domain.provider.model.AIProviderConfig
import com.aicode.feature.agent.domain.provider.model.ModelMetadata
import com.aicode.feature.settings.domain.repository.AIProviderRepository
import java.net.URI
import java.net.URISyntaxException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import com.aicode.feature.agent.domain.provider.PluginProviderIds

/**
 * 插件运行时的提供商注册与维护入口。
 *
 * 提供商由插件在运行时动态注册，而不是写在清单里：插件启动本地服务或拿到上游地址后，
 * 通过 [register] 登记格式、地址与新端点选项，再维护模型与 API Key。可操作范围限定为
 * 本插件注册的条目——提供商 ID 必须解析到 `plugin:<插件ID>:<局部ID>`，其它插件的条目一律按不存在处理。
 *
 * 接口只写不读密钥：[setApiKey] 覆盖单 Key 字段，从不返回旧值；[listModels] 只返回
 * 模型列表与当前选中模型，不暴露地址、请求头或凭据。
 */
@Singleton
class PluginProviderService @Inject constructor(
    private val pluginManager: PluginManager,
    private val providerRegistrar: PluginProviderRegistrar,
    private val providerRepository: AIProviderRepository,
    private val modelMetadataService: ModelMetadataService,
    private val customModelMetadataStore: CustomModelMetadataStore,
    private val defaultModelSettingsRepository: DefaultModelSettingsRepository,
    private val visionModelSettingsRepository: VisionModelSettingsRepository,
    private val imageGenModelSettingsRepository: ImageGenModelSettingsRepository,
    private val compactionModelSettingsRepository: CompactionModelSettingsRepository,
    private val titleModelSettingsRepository: TitleModelSettingsRepository,
    private val subagentTierSettingsRepository: SubagentTierSettingsRepository
) {

    /**
     * 注册或更新一个提供商。同一局部 ID 再次注册只会刷新路由字段（格式、地址、新端点开关），
     * 保留使用者改过的名称、模型、Key 与代理配置。
     */
    suspend fun register(pluginId: String, params: JsonObject): JsonElement {
        val localId = requireLocalId(pluginId, params)
        val name = PluginHostPaths.requireString(params, "name").trim()
        if (name.isEmpty() || name.length > MAX_PROVIDER_NAME_CHARS) {
            throw paramInvalid("name is blank or too long")
        }
        val format = PluginHostPaths.requireString(params, "format").trim()
        if (format !in PluginProviderFormats.ALL) throw paramInvalid("unsupported provider format: $format")
        val baseUrl = readBaseUrl(params["baseUrl"]) ?: throw paramInvalid("baseUrl must be an absolute http(s) url")
        val (useResponseApi, useResponseWebSocket) = readProviderOptions(params)
        if (format == PluginProviderFormats.ANTHROPIC && (useResponseApi || useResponseWebSocket)) {
            throw paramInvalid("options are not supported for anthropic format")
        }
        if (useResponseWebSocket && !useResponseApi) {
            throw paramInvalid("useResponseWebSocket requires useResponseApi")
        }
        if (format == PluginProviderFormats.GEMINI && useResponseWebSocket) {
            throw paramInvalid("useResponseWebSocket is only supported for openai format")
        }
        val id = PluginProviderIds.idOf(pluginId, localId)
        val created = providerRepository.getProviderById(id) == null
        val config = providerRegistrar.register(
            pluginId,
            PluginProviderSpec(
                localId = localId,
                name = name,
                format = format,
                baseUrl = baseUrl,
                useResponseApi = useResponseApi,
                useResponseWebSocket = useResponseWebSocket
            )
        )
        return buildJsonObject {
            put("providerId", config.id)
            put("format", format)
            put("baseUrl", config.baseUrl)
            put("useResponseApi", config.useResponseApi)
            put("useResponseWebSocket", config.useResponseWebSocket)
            put("created", created)
        }
    }

    /** 注销本插件注册过的一个提供商；不存在时返回 `removed: false`。 */
    suspend fun unregister(pluginId: String, params: JsonObject): JsonElement {
        requireActivePlugin(pluginId)
        val id = resolveProviderId(pluginId, params)
        val removed = providerRepository.getProviderById(id) != null
        if (removed) providerRepository.deleteProvider(id)
        return buildJsonObject {
            put("providerId", id)
            put("removed", removed)
        }
    }

    /** 动态更新插件提供商的服务地址；本机服务端口变化时不必重传完整注册信息。 */
    suspend fun setBaseUrl(pluginId: String, params: JsonObject): JsonElement {
        val config = requireOwnedProvider(pluginId, params)
        val baseUrl = readBaseUrl(params["baseUrl"]) ?: throw paramInvalid("baseUrl must be an absolute http(s) url")
        providerRepository.saveProvider(config.copy(baseUrl = baseUrl))
        return buildJsonObject {
            put("providerId", config.id)
            put("baseUrl", baseUrl)
        }
    }

    /** 读取插件自己提供商当前配置的模型列表；不访问上游服务。 */
    suspend fun listModels(pluginId: String, params: JsonObject): JsonElement {
        val config = requireOwnedProvider(pluginId, params)
        return modelsJson(config)
    }

    /**
     * 追加一个模型；重复添加视为成功，提供商还没有选中模型时自动选中它。
     * 可通过 options 同时写入上下文窗口、能力位、思考档位与单价等元数据。
     */
    suspend fun addModel(pluginId: String, params: JsonObject): JsonElement {
        val config = requireOwnedProvider(pluginId, params)
        val model = requireModel(params)
        val existing = model in config.models
        if (!existing && config.models.size >= MAX_MODELS_PER_PROVIDER) {
            throw PluginHostException("MODEL_LIMIT", "provider has too many models")
        }
        val models = if (existing) config.models else config.models + model
        if (!existing) providerRepository.updateModels(config.id, models)
        val effectiveModel = config.effectiveModel
        val selectedModel = if (effectiveModel.isBlank() || effectiveModel !in models) {
            providerRepository.setSelectedModel(config.id, model)
            model
        } else {
            config.selectedModel
        }
        applyModelMetadata(config, model, params)
        return modelsJson(config.copy(models = models, selectedModel = selectedModel), model = model)
    }

    /** 删除一个模型；模型不存在视为成功，删除的正好是选中模型时回退到剩余模型。 */
    suspend fun deleteModel(pluginId: String, params: JsonObject): JsonElement {
        val config = requireOwnedProvider(pluginId, params)
        val model = requireModel(params)
        if (model !in config.models) {
            customModelMetadataStore.remove(config.id, model)
            return modelsJson(config, model = model, removed = false)
        }
        val models = config.models.filterNot { it == model }
        providerRepository.updateModels(config.id, models)
        customModelMetadataStore.remove(config.id, model)
        val selectedModel = if (config.effectiveModel == model) {
            val fallback = models.firstOrNull()
                ?: config.defaultModel.takeIf { it in models }.orEmpty()
            providerRepository.setSelectedModel(config.id, fallback)
            fallback
        } else {
            config.selectedModel
        }
        clearModelBindings(config.id, model)
        return modelsJson(
            config.copy(models = models, selectedModel = selectedModel),
            model = model,
            removed = true
        )
    }

    /** 修改模型上下文窗口；自动识别不到的插件模型由插件自己给出准确值。 */
    suspend fun setModelContext(pluginId: String, params: JsonObject): JsonElement {
        val config = requireOwnedProvider(pluginId, params)
        val model = requireModel(params)
        if (model !in config.models) {
            throw PluginHostException("MODEL_NOT_AVAILABLE", "model is not added to provider: $model")
        }
        val contextTokens = optionalPositiveInt(params, "contextTokens")
            ?: throw PluginHostException("PARAM_MISSING", "contextTokens is required")
        applyModelContext(config, model, contextTokens)
        return buildJsonObject {
            put("providerId", config.id)
            put("model", model)
            put("contextTokens", contextTokens)
        }
    }

    /** 设置插件提供商使用的单 Key；空串表示清除，值只加密落盘、不回显。 */
    suspend fun setApiKey(pluginId: String, params: JsonObject): JsonElement {
        val config = requireOwnedProvider(pluginId, params)
        val apiKey = PluginHostPaths.requireString(params, "apiKey").filterNot { it.isWhitespace() }
        if (apiKey.toByteArray(Charsets.UTF_8).size > MAX_API_KEY_BYTES) {
            throw PluginHostException("TOO_LARGE", "apiKey too large")
        }
        providerRepository.setProviderApiKey(config.id, apiKey)
        val updated = providerRepository.getProviderById(config.id)
        return buildJsonObject {
            put("providerId", config.id)
            put("hasKey", updated?.hasUsableApiKey == true)
        }
    }

    /**
     * 解析并校验目标提供商：只接受本插件注册过的条目，局部 ID 与全局 ID 均可。
     */
    private suspend fun requireOwnedProvider(pluginId: String, params: JsonObject): AIProviderConfig {
        requireActivePlugin(pluginId)
        val id = resolveProviderId(pluginId, params)
        return providerRepository.getProviderById(id) ?: throw providerNotFound(id)
    }

    private suspend fun requireActivePlugin(pluginId: String) {
        pluginManager.ensureLoaded()
        pluginManager.plugins.value.firstOrNull { it.id == pluginId && it.isActive }
            ?: throw PluginHostException("PLUGIN_INACTIVE", "plugin is not active: $pluginId")
    }

    /** 把局部 ID 或全局 ID 统一解析成本插件名下的全局 ID。 */
    private fun resolveProviderId(pluginId: String, params: JsonObject): String {
        val raw = PluginHostPaths.requireString(params, "providerId").trim()
        if (raw.isEmpty()) throw paramInvalid("providerId is blank")
        if (raw.length > MAX_PROVIDER_ID_CHARS) throw paramInvalid("providerId too long")
        if (!PluginProviderIds.isPluginId(raw)) {
            if (!PluginProviderIds.isValidLocalId(raw)) throw providerNotFound(raw)
            return PluginProviderIds.idOf(pluginId, raw)
        }
        if (PluginProviderIds.pluginIdOf(raw) != pluginId) throw providerNotFound(raw)
        val localId = PluginProviderIds.localIdOf(raw) ?: throw providerNotFound(raw)
        return PluginProviderIds.idOf(pluginId, localId)
    }

    private fun requireLocalId(pluginId: String, params: JsonObject): String {
        val raw = PluginHostPaths.requireString(params, "providerId").trim()
        if (raw.isEmpty() || raw.length > MAX_PROVIDER_ID_CHARS) {
            throw paramInvalid("providerId is blank or too long")
        }
        val localId = if (PluginProviderIds.isPluginId(raw)) {
            if (PluginProviderIds.pluginIdOf(raw) != pluginId) throw providerNotFound(raw)
            PluginProviderIds.localIdOf(raw) ?: throw providerNotFound(raw)
        } else {
            raw
        }
        if (!PluginProviderIds.isValidLocalId(localId)) throw paramInvalid("providerId is invalid")
        return localId
    }

    /** 把 addModel 携带的元数据合并到自动解析值上；未提供的字段保留自动值。 */
    private suspend fun applyModelMetadata(config: AIProviderConfig, model: String, params: JsonObject) {
        if (MODEL_METADATA_KEYS.none { params.containsKey(it) }) return
        val current = modelMetadataService.resolve(config.id, config.type, model)
        var meta = current.copy(id = model)
        if (params.containsKey("displayName")) {
            meta = meta.copy(displayName = readNullableText(params, "displayName", MAX_MODEL_CHARS) ?: model)
        }
        if (params.containsKey("contextTokens")) {
            meta = meta.copy(contextTokens = readPositiveInt(params, "contextTokens", MAX_CONTEXT_TOKENS) ?: 0)
        }
        if (params.containsKey("inputTokens")) {
            meta = meta.copy(inputTokens = readNullablePositiveInt(params, "inputTokens", MAX_MODEL_TOKENS))
        }
        if (params.containsKey("outputTokens")) {
            meta = meta.copy(outputTokens = readNullablePositiveInt(params, "outputTokens", MAX_MODEL_TOKENS))
        }
        if (params.containsKey("supportsTools")) {
            meta = meta.copy(supportsTools = readBoolean(params, "supportsTools", meta.supportsTools))
        }
        if (params.containsKey("supportsVision")) {
            meta = meta.copy(supportsVision = readBoolean(params, "supportsVision", meta.supportsVision))
        }
        if (params.containsKey("supportsReasoning")) {
            meta = meta.copy(supportsReasoning = readBoolean(params, "supportsReasoning", meta.supportsReasoning))
        }
        if (params.containsKey("supportsCustomTemperature")) {
            meta = meta.copy(
                supportsCustomTemperature = readBoolean(
                    params,
                    "supportsCustomTemperature",
                    meta.supportsCustomTemperature
                )
            )
        }
        if (params.containsKey("supportsImageOutput")) {
            meta = meta.copy(
                supportsImageOutput = readBoolean(params, "supportsImageOutput", meta.supportsImageOutput)
            )
        }
        if (params.containsKey("modelType")) {
            val raw = readNullableText(params, "modelType", MAX_MODEL_CHARS) ?: "chat"
            meta = meta.copy(
                modelType = ModelMetadata.ModelType.values()
                    .firstOrNull { it.name.equals(raw, ignoreCase = true) }
                    ?: throw paramInvalid("modelType must be chat or embedding")
            )
        }
        if (params.containsKey("reasoningLevels")) {
            meta = meta.copy(reasoningLevels = readReasoningLevels(params))
        }
        if (params.containsKey("reasoningCanDisable")) {
            meta = meta.copy(
                reasoningCanDisable = readBoolean(params, "reasoningCanDisable", meta.reasoningCanDisable)
            )
        }
        if (params.containsKey("reasoningBudgetMin")) {
            meta = meta.copy(
                reasoningBudgetMin = readNullablePositiveInt(params, "reasoningBudgetMin", MAX_MODEL_TOKENS)
            )
        }
        if (params.containsKey("reasoningBudgetMax")) {
            meta = meta.copy(
                reasoningBudgetMax = readNullablePositiveInt(params, "reasoningBudgetMax", MAX_MODEL_TOKENS)
            )
        }
        if (params.containsKey("reasoningDefaultLevel")) {
            meta = meta.copy(
                reasoningDefaultLevel = readNullableText(params, "reasoningDefaultLevel", MAX_REASONING_LEVEL_CHARS)
            )
        }
        if (params.containsKey("inputCostUsdPerM")) {
            meta = meta.copy(inputCostUsdPerM = readNullablePrice(params, "inputCostUsdPerM"))
        }
        if (params.containsKey("outputCostUsdPerM")) {
            meta = meta.copy(outputCostUsdPerM = readNullablePrice(params, "outputCostUsdPerM"))
        }
        if (params.containsKey("cacheReadCostUsdPerM")) {
            meta = meta.copy(cacheReadCostUsdPerM = readNullablePrice(params, "cacheReadCostUsdPerM"))
        }
        if (params.containsKey("cacheWriteCostUsdPerM")) {
            meta = meta.copy(cacheWriteCostUsdPerM = readNullablePrice(params, "cacheWriteCostUsdPerM"))
        }
        customModelMetadataStore.put(config.id, model, meta)
    }

    /** 只写上下文窗口，保留其它自动解析与自定义元数据。 */
    private suspend fun applyModelContext(config: AIProviderConfig, model: String, contextTokens: Int) {
        applyModelMetadata(config, model, buildJsonObject { put("contextTokens", contextTokens) })
    }

    private fun readProviderOptions(params: JsonObject): Pair<Boolean, Boolean> {
        val raw = params["options"]
        if (raw == null || raw is JsonNull) return false to false
        val obj = raw as? JsonObject ?: throw paramInvalid("options must be an object")
        obj.keys.firstOrNull { it != "useResponseApi" && it != "useResponseWebSocket" }?.let {
            throw paramInvalid("unknown option: $it")
        }
        return readOptionBoolean(obj, "useResponseApi") to readOptionBoolean(obj, "useResponseWebSocket")
    }

    private fun readOptionBoolean(params: JsonObject, key: String): Boolean {
        val raw = params[key] ?: return false
        if (raw is JsonNull) return false
        return (raw as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
            ?: throw paramInvalid("options.$key must be a boolean")
    }

    private fun readBaseUrl(raw: JsonElement?): String? {
        val text = (raw as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
            ?.takeIf { it.isNotEmpty() } ?: return null
        if (text.length > MAX_PROVIDER_URL) return null
        val uri = try {
            URI(text)
        } catch (e: URISyntaxException) {
            return null
        }
        val valid = (uri.scheme == "http" || uri.scheme == "https") &&
            !uri.host.isNullOrBlank() && uri.userInfo == null &&
            uri.rawQuery == null && uri.rawFragment == null
        return if (valid) text.trimEnd('/') else null
    }

    private fun readBoolean(params: JsonObject, key: String, default: Boolean): Boolean {
        val raw = params[key] ?: return default
        if (raw is JsonNull) return false
        return (raw as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
            ?: throw paramInvalid("$key must be a boolean")
    }

    private fun readNullableText(params: JsonObject, key: String, maxChars: Int): String? {
        val raw = params[key] ?: return null
        if (raw is JsonNull) return null
        val text = (raw as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
            ?: throw paramInvalid("$key must be a string")
        if (text.length > maxChars) throw paramInvalid("$key too long")
        return text.ifEmpty { null }
    }

    private fun readPositiveInt(params: JsonObject, key: String, max: Int): Int? {
        val raw = params[key] ?: return null
        if (raw is JsonNull) return null
        val value = (raw as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
            ?: throw paramInvalid("$key must be a positive integer")
        if (value !in 1..max) throw paramInvalid("$key is out of range")
        return value
    }

    private fun readNullablePositiveInt(params: JsonObject, key: String, max: Int): Int? {
        if (params[key] is JsonNull) return null
        return readPositiveInt(params, key, max)
    }

    private fun readNullablePrice(params: JsonObject, key: String): Double? {
        val raw = params[key] ?: return null
        if (raw is JsonNull) return null
        val value = (raw as? JsonPrimitive)?.takeIf { !it.isString }?.content?.trim()?.toDoubleOrNull()
            ?: throw paramInvalid("$key must be a non-negative number")
        if (!value.isFinite() || value < 0.0 || value > MAX_MODEL_PRICE) {
            throw paramInvalid("$key is out of range")
        }
        return value
    }

    private fun readReasoningLevels(params: JsonObject): List<String>? {
        val raw = params["reasoningLevels"] ?: return null
        if (raw is JsonNull) return null
        val array = raw as? JsonArray ?: throw paramInvalid("reasoningLevels must be an array")
        if (array.size > MAX_REASONING_LEVELS) throw paramInvalid("too many reasoningLevels")
        val levels = array.map { element ->
            val text = (element as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
                ?: throw paramInvalid("reasoningLevels items must be strings")
            if (text.isEmpty() || text.length > MAX_REASONING_LEVEL_CHARS) {
                throw paramInvalid("reasoningLevels item is blank or too long")
            }
            text
        }
        return levels.distinct().takeIf { it.isNotEmpty() }
    }

    private fun optionalPositiveInt(params: JsonObject, key: String): Int? =
        readPositiveInt(params, key, MAX_CONTEXT_TOKENS)


    private fun requireModel(params: JsonObject): String {
        val model = PluginHostPaths.requireString(params, "model")
            .filterNot { it == '\n' || it == '\r' || it == '\t' }
            .trim()
        if (model.isEmpty()) throw paramInvalid("model is blank")
        if (model.length > MAX_MODEL_CHARS) throw paramInvalid("model too long")
        return model
    }

    private fun modelsJson(
        config: AIProviderConfig,
        model: String? = null,
        removed: Boolean? = null
    ): JsonElement = buildJsonObject {
        put("providerId", config.id)
        model?.let { put("model", it) }
        put("models", JsonArray(config.models.map { JsonPrimitive(it) }))
        put("selectedModel", config.selectedModel)
        removed?.let { put("removed", it) }
    }

    /** 模型被插件删除后，清掉仍指向它的默认 / 识图 / 生图 / 压缩 / 标题 / 子代理档位绑定。 */
    private suspend fun clearModelBindings(providerId: String, model: String) {
        if (defaultModelSettingsRepository.getDefaultProviderId() == providerId &&
            defaultModelSettingsRepository.getDefaultModel() == model
        ) {
            defaultModelSettingsRepository.clear()
        }
        if (visionModelSettingsRepository.getVisionProviderId() == providerId &&
            visionModelSettingsRepository.getVisionModel() == model
        ) {
            visionModelSettingsRepository.clear()
        }
        if (imageGenModelSettingsRepository.getImageGenProviderId() == providerId &&
            imageGenModelSettingsRepository.getImageGenModel() == model
        ) {
            imageGenModelSettingsRepository.clear()
        }
        if (compactionModelSettingsRepository.getCompactionProviderId() == providerId &&
            compactionModelSettingsRepository.getCompactionModel() == model
        ) {
            compactionModelSettingsRepository.clear()
        }
        if (titleModelSettingsRepository.getTitleProviderId() == providerId &&
            titleModelSettingsRepository.getTitleModel() == model
        ) {
            titleModelSettingsRepository.clear()
        }
        subagentTierSettingsRepository.snapshot()
            .filterValues { it.providerId == providerId && it.model == model }
            .keys
            .forEach { subagentTierSettingsRepository.clear(it) }
    }

    private fun providerNotFound(providerId: String): PluginHostException =
        PluginHostException("PROVIDER_NOT_FOUND", "provider not registered by this plugin: $providerId")

    private fun paramInvalid(message: String): PluginHostException =
        PluginHostException("PARAM_INVALID", message)

    private companion object {
        const val MAX_MODELS_PER_PROVIDER = 500
        const val MAX_MODEL_CHARS = 200
        const val MAX_MODEL_TOKENS = 100_000_000
        const val MAX_MODEL_PRICE = 1_000_000.0
        const val MAX_PROVIDER_ID_CHARS = 200
        const val MAX_PROVIDER_NAME_CHARS = 80
        const val MAX_PROVIDER_URL = 2048
        const val MAX_REASONING_LEVELS = 32
        const val MAX_REASONING_LEVEL_CHARS = 64
        const val MAX_API_KEY_BYTES = 16 * 1024
        const val MAX_CONTEXT_TOKENS = 10_000_000

        val MODEL_METADATA_KEYS = setOf(
            "displayName", "contextTokens", "inputTokens", "outputTokens",
            "supportsTools", "supportsVision", "supportsReasoning",
            "supportsCustomTemperature", "supportsImageOutput", "modelType",
            "reasoningLevels", "reasoningCanDisable", "reasoningBudgetMin",
            "reasoningBudgetMax", "reasoningDefaultLevel",
            "inputCostUsdPerM", "outputCostUsdPerM", "cacheReadCostUsdPerM", "cacheWriteCostUsdPerM"
        )
    }
}
